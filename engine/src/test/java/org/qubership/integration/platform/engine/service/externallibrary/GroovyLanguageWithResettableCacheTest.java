package org.qubership.integration.platform.engine.service.externallibrary;

import groovy.lang.GroovyShell;
import groovy.lang.Script;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.language.groovy.GroovyLanguage;
import org.apache.camel.support.LRUCacheFactory;
import org.apache.camel.support.cache.SimpleLRUCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class GroovyLanguageWithResettableCacheTest {

    private DefaultCamelContext camelContext;
    private GroovyLanguageWithResettableCache language;

    @BeforeEach
    void setUp() {
        camelContext = new DefaultCamelContext();
        camelContext.start();
        language = new GroovyLanguageWithResettableCache();
        language.setCamelContext(camelContext);
        language.start();
    }

    @AfterEach
    void tearDown() {
        language.stop();
        camelContext.stop();
    }

    @Test
    void shouldKeepStrongReferencesUntilTheLanguageStops() throws Exception {
        Field field = GroovyLanguage.class.getDeclaredField("scriptCache");
        field.setAccessible(true);
        Map<?, ?> cache = (Map<?, ?>) field.get(language);

        language.evaluate("'hello'", new HashMap<>(), String.class);

        assertInstanceOf(SimpleLRUCache.class, cache);
        assertTrue(cache.containsKey("'hello'"));
        language.stop();
        assertTrue(cache.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseCamelsCacheWhenStrongCacheCreationFails() {
        GroovyLanguageWithResettableCache fallback;
        try (var factory = mockStatic(LRUCacheFactory.class, CALLS_REAL_METHODS)) {
            factory.when(() -> LRUCacheFactory.newLRUCache(16, 1000, true))
                    .thenThrow(new IllegalStateException("Cache unavailable"));
            factory.clearInvocations();

            fallback = new GroovyLanguageWithResettableCache();
            factory.verify(() -> LRUCacheFactory.newLRUCache(16, 1000, true));
        }

        fallback.setCamelContext(camelContext);
        fallback.start();
        try {
            Class<Script> compiled = (Class<Script>) new GroovyShell().getClassLoader().parseClass("'cached'");
            fallback.addScriptToCache("'not compiled'", compiled);
            assertEquals("cached", fallback.evaluate("'not compiled'", new HashMap<>(), String.class));
        } finally {
            fallback.stop();
        }
    }

    // The key and script disagree so the result tells us whether Camel used the cached class.
    @Test
    @SuppressWarnings("unchecked")
    void shouldEvaluateTheScriptThatWasAddedToTheCache() {
        Class<Script> compiled = (Class<Script>) new GroovyShell().getClassLoader().parseClass("'cached'");

        language.addScriptToCache("'not compiled'", compiled);

        assertEquals("cached", language.evaluate("'not compiled'", new HashMap<>(), String.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldDropCachedScriptsOnReset() {
        Class<Script> compiled = (Class<Script>) new GroovyShell().getClassLoader().parseClass("'cached'");
        language.addScriptToCache("'not compiled'", compiled);
        // Without this the test passes vacuously when the cache write itself is the broken half.
        assertEquals("cached", language.evaluate("'not compiled'", new HashMap<>(), String.class));

        language.resetScriptCache();

        assertEquals("not compiled", language.evaluate("'not compiled'", new HashMap<>(), String.class));
    }
}
