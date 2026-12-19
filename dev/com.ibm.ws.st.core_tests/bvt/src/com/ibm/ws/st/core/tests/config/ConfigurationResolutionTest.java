/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/
package com.ibm.ws.st.core.tests.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.wst.server.core.IModule;
import org.eclipse.wst.server.core.IModuleType;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Element;

import com.ibm.ws.st.core.internal.OutOfSyncApplicationPrompt;
import com.ibm.ws.st.core.internal.PublishHelper;
import com.ibm.ws.st.core.internal.SchemaLocationProvider;
import com.ibm.ws.st.core.internal.ServerExtensionWrapper;
import com.ibm.ws.st.core.internal.UserDirectory;
import com.ibm.ws.st.core.internal.WebSphereRuntime;
import com.ibm.ws.st.core.internal.WebSphereServer;
import com.ibm.ws.st.core.internal.WebSphereServerBehaviour;
import com.ibm.ws.st.core.internal.WebSphereServerInfo;
import com.ibm.ws.st.core.internal.config.ConfigUtils;
import com.ibm.ws.st.core.internal.config.ConfigVars;
import com.ibm.ws.st.core.internal.config.ConfigurationFile;
import com.ibm.ws.st.core.internal.config.ModuleConfiguration;

public class ConfigurationResolutionTest {
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private File directory;
    private WebSphereServerInfo server;
    private int scans;

    private Field temporaryRuntime;
    private Object previousRuntime;

    @Before
    public void setup() throws Exception {
        // WebSphereRuntime registers itself globally for unsaved server schemas.
        temporaryRuntime = SchemaLocationProvider.class.getDeclaredField("tempRuntime");
        temporaryRuntime.setAccessible(true);
        previousRuntime = temporaryRuntime.get(null);
        WebSphereRuntime runtime = new WebSphereRuntime() {
            @Override
            public IPath getRuntimeLocation() {
                return Path.fromOSString(temp.getRoot().getAbsolutePath());
            }

            @Override
            public URL getConfigurationSchemaURL(URI uri) {
                return ConfigurationFile.class.getResource("/server.xsd");
            }

            @Override
            public void getVariables(ConfigVars vars) {
                // No installed runtime required.
            }

            @Override
            public List<WebSphereServerInfo> getWebSphereServerInfos() {
                return Collections.singletonList(server);
            }
        };
        UserDirectory user = new UserDirectory(runtime, runtime.getRuntimeLocation().append("usr"), null);
        server = new WebSphereServerInfo("test", user, runtime) {
            @Override
            public URL getConfigurationSchemaURL() {
                return ConfigurationFile.class.getResource("/server.xsd");
            }

            @Override
            public IPath getConfigDefaultDropinsPath() {
                // A warm, unchanged cache checks this directory once per full scan.
                scans++;
                return super.getConfigDefaultDropinsPath();
            }
        };
        directory = server.getServerPath().toFile();
        Files.createDirectories(directory.toPath());
    }

    @After
    public void restoreRuntime() throws IllegalAccessException {
        if (server != null && temporaryRuntime.get(null) == server.getWebSphereRuntime())
            temporaryRuntime.set(null, previousRuntime);
    }

    private File write(String path, String content) throws IOException {
        File file = new File(directory, path);
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), ("<server>" + content + "</server>").getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    public void applicationsShareOneValidation() throws IOException {
        write("server.xml", "");
        for (int i = 0; i < 14; i++) {
            write("configDropins/defaults/app" + i + ".xml", "<enterpriseApplication id=\"app" + i + "\" location=\"app" + i + ".ear\"/>");
        }
        ConfigurationFile root = server.getConfigRoot();
        assertEquals(14, root.getApplications().length);
        scans = 0;
        for (int i = 0; i < 14; i++) {
            assertEquals(14, root.getApplications().length);
        }
        System.out.println("Full validations for 14 application queries: " + scans);
        assertEquals(14, scans);

        File added = write("configDropins/defaults/added.xml", "<webApplication id=\"extra\" location=\"extra.war\"/>");
        assertEquals(15, root.getApplications().length);
        Files.delete(added.toPath());
        assertEquals(14, root.getApplications().length);
    }

    @Test
    public void variablesShareValidationAcrossIncludes() throws IOException {
        StringBuilder includes = new StringBuilder();
        for (int i = 0; i < 14; i++) {
            includes.append("<include location='part").append(i).append(".xml'/>");
            write("part" + i + ".xml", "<variable name='port' value='" + i + "'/>");
        }
        write("server.xml", includes.toString());
        ConfigurationFile root = server.getConfigRoot();
        scans = 0;
        ConfigVars vars = new ConfigVars();
        ConfigUtils.getVariables(root, vars);
        assertEquals("13", vars.getValue("port"));
        assertEquals(1, scans);

        Files.delete(new File(directory, "part13.xml").toPath());
        vars = new ConfigVars();
        ConfigUtils.getVariables(root, vars);
        assertEquals("12", vars.getValue("port"));
    }

    @Test
    public void moduleIndexPreservesFirstMatchAndRefreshesBetweenPasses() throws IOException {
        write("server.xml", "<enterpriseApplication id='one' name='same' location='first.ear'/>"
                           + "<enterpriseApplication id='two' name='same' location='second.ear'/>"
                           + "<library id='shared'/>");
        server.getConfigRoot();
        scans = 0;
        ModuleConfiguration pass = new ModuleConfiguration(() -> server);
        assertEquals("first.ear", pass.getApplication("same").getLocation());
        assertTrue(pass.hasSharedLibrary("shared"));
        assertFalse(pass.hasSharedLibrary("other"));
        assertNull(pass.getApplication("missing"));
        assertEquals(1, scans);

        write("configDropins/overrides/extra.xml", "<library id='other'/>");
        ModuleConfiguration next = new ModuleConfiguration(() -> server);
        assertTrue(next.hasSharedLibrary("other"));
        assertFalse(pass.hasSharedLibrary("other"));
    }

    private IModule ear(String name) {
        IModuleType type = (IModuleType) Proxy.newProxyInstance(IModuleType.class.getClassLoader(), new Class<?>[] { IModuleType.class },
                                                              (proxy, method, args) -> "jst.ear");
        return (IModule) Proxy.newProxyInstance(IModule.class.getClassLoader(), new Class<?>[] { IModule.class }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getModuleType":
                    return type;
                case "isExternal":
                    return false;
                case "getName":
                    return name;
                case "getProject":
                    return null;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    throw new AssertionError(method);
            }
        });
    }

    @Test
    public void promptValidatesOnceForAllPublishedEars() throws IOException {
        write("server.xml", "");
        List<IModule[]> modules = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            write("configDropins/defaults/app" + i + ".xml", "<enterpriseApplication id='app" + i + "' location='app" + i + ".ear'/>");
            modules.add(new IModule[] { ear("app" + i) });
        }
        List<ServerExtensionWrapper> extensions = new ArrayList<>();
        WebSphereServer ws = new WebSphereServer() {
            @Override
            protected ServerExtensionWrapper[] getServerExtensions() {
                return extensions.toArray(new ServerExtensionWrapper[extensions.size()]);
            }

            @Override
            public WebSphereServerInfo getServerInfo() {
                return ConfigurationResolutionTest.this.server;
            }
        };
        for (IConfigurationElement element : Platform.getExtensionRegistry().getConfigurationElementsFor("com.ibm.ws.st.core.serverExtensions")) {
            extensions.add(new ServerExtensionWrapper(element) {
                {
                    initServer(ws);
                }
            });
        }
        PublishHelper helper = new PublishHelper(new WebSphereServerBehaviour() {
            @Override
            public WebSphereServer getWebSphereServer() {
                return ws;
            }

            @Override
            public IPath getTempDirectory() {
                return Path.fromOSString(temp.getRoot().getAbsolutePath());
            }
        });
        OutOfSyncApplicationPrompt prompt = new OutOfSyncApplicationPrompt();
        server.getConfigRoot().getApplications();
        scans = 0;
        prompt.prePromptAction(modules, helper, null);
        assertFalse(prompt.isActive());
        assertEquals(1, scans);

        Files.delete(new File(directory, "configDropins/defaults/app7.xml").toPath());
        prompt.prePromptAction(modules, helper, null);
        assertEquals(1, prompt.getIssues().length);
        assertTrue(prompt.getIssues()[0].getSummary().contains("app7"));
    }

    private String port(ConfigurationFile root) {
        List<Element> endpoints = ConfigUtils.getResolvedElements(root.getDocument(), root.getURI(), server,
                                                                  server.getUserDirectory(), "httpEndpoint", "id");
        assertEquals(1, endpoints.size());
        return endpoints.get(0).getAttribute("httpPort");
    }

    private String endpoint(int port) {
        return "<httpEndpoint id=\"test\" httpPort=\"" + port + "\"/>";
    }

    @Test
    public void nestedIncludesAndDropinChanges() throws IOException {
        write("server.xml", "<include location=\"${server.config.dir}/one.xml\"/>");
        write("one.xml", "<include location=\"two.xml\"/>");
        File nested = write("two.xml", endpoint(9080) + "<include location=\"one.xml\"/>");
        write("configDropins/defaults/first.xml", endpoint(9081));
        ConfigurationFile root = server.getConfigRoot();
        scans = 0;
        assertEquals("9080", port(root));
        assertEquals(1, scans);

        long original = nested.lastModified();
        write("two.xml", endpoint(9082));
        Files.setLastModifiedTime(nested.toPath(), FileTime.fromMillis(original + 5000));
        assertEquals("9082", port(root));
        File override = write("configDropins/overrides/last.xml", endpoint(9083));
        assertEquals("9083", port(root));
        Files.delete(override.toPath());
        assertEquals("9082", port(root));
        Files.delete(nested.toPath());
        assertEquals("9081", port(root));
        write("two.xml", endpoint(9084));
        assertEquals("9084", port(root));
    }
}
