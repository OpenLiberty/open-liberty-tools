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
package com.ibm.ws.st.core.internal.config;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.ibm.ws.st.core.internal.WebSphereServerInfo;
import com.ibm.ws.st.core.internal.config.ConfigurationFile.Application;

/**
 * Lazy indexes for one read-only pass over published modules. Confined to the
 * calling thread and discarded before any prompt response can modify the server.
 */
public final class ModuleConfiguration {
    private final Supplier<WebSphereServerInfo> server;
    private final ConfigUtils.Resolution resolution = new ConfigUtils.Resolution();
    private ConfigurationFile root;
    private Map<String, Application> applications;
    private Set<String> libraries;

    public ModuleConfiguration(Supplier<WebSphereServerInfo> server) {
        this.server = server;
    }

    private ConfigurationFile getRoot() {
        if (root == null)
            root = resolution.snapshot(server.get()).getRoot();
        return root;
    }

    public Application getApplication(String name) {
        if (applications == null) {
            Map<String, Application> byName = new HashMap<>();
            for (Application app : getRoot().getApplications(resolution)) {
                // The original module search stopped at the first matching name.
                byName.putIfAbsent(app.getName(), app);
            }
            applications = byName;
        }
        return applications.get(name);
    }

    public boolean hasSharedLibrary(String id) {
        if (libraries == null)
            libraries = new HashSet<>(Arrays.asList(getRoot().getSharedLibraryIds(resolution)));
        return libraries.contains(id);
    }
}
