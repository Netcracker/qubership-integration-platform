/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.engine.service.externallibrary;

import groovy.lang.Script;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.CamelContext;
import org.apache.camel.language.groovy.GroovyLanguage;
import org.apache.camel.support.LRUCacheFactory;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;

@Slf4j
public class GroovyLanguageWithResettableCache extends GroovyLanguage {
    public static final String NAME = "groovy";

    public GroovyLanguageWithResettableCache() {
        // Keep Camel's capacity and eviction policy. Soft references let GC discard active scripts.
        try {
            scriptCacheField().set(this, LRUCacheFactory.newLRUCache(16, 1000, true));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            log.error("Failed to install the strong Groovy script cache. Using Camel's default cache.", exception);
        }
    }

    // A stopping context clears the script cache of every language it resolved, so each context gets its own
    public static GroovyLanguageWithResettableCache bindTo(CamelContext context) {
        GroovyLanguageWithResettableCache language = new GroovyLanguageWithResettableCache();
        context.getRegistry().bind(NAME, language);
        return language;
    }

    // Empty once the context has stopped, because the stop empties its registry
    public static Optional<GroovyLanguageWithResettableCache> of(CamelContext context) {
        return Optional.ofNullable(context.getRegistry().lookupByNameAndType(NAME, GroovyLanguageWithResettableCache.class));
    }

    public void resetScriptCache() {
        log.debug("Resetting groovy script cache");
        try {
            Map<?, ?> scriptCache = (Map<?, ?>) scriptCacheField().get(this);
            scriptCache.clear();
        } catch (Exception exception) {
            log.error("Failed to reset groovy script cache", exception);
        }
    }

    public void addScriptToCache(String key, Class<Script> scriptClass) {
        log.debug("Adding compiled groovy script to cache");
        try {
            tryAddScriptToCache(key, scriptClass);
        } catch (Exception exception) {
            log.error("Failed to add compiled groovy script to cache", exception);
        }
    }

    private static Field scriptCacheField() throws NoSuchFieldException {
        Field field = GroovyLanguage.class.getDeclaredField("scriptCache");
        field.setAccessible(true);
        return field;
    }

    private void tryAddScriptToCache(String key, Class<Script> scriptClass)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method = this.getClass().getSuperclass().getDeclaredMethod("addScriptToCache", String.class, Class.class);
        method.setAccessible(true);
        method.invoke(this, key, scriptClass);
    }
}
