package org.qubership.integration.platform.openapi;

import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.ScanResult;
import io.swagger.v3.oas.integration.api.OpenAPIConfiguration;
import io.swagger.v3.oas.integration.api.OpenApiScanner;
import io.swagger.v3.oas.models.OpenAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Discovers Spring {@code @RestController} classes and OpenAPI configuration classes from the
 * configured resource packages without starting a Spring application context.
 */
public class SpringMvcOpenApiScanner implements OpenApiScanner {

    private static final Logger LOG = LoggerFactory.getLogger(SpringMvcOpenApiScanner.class);
    private static final String REST_CONTROLLER_ANNOTATION = RestController.class.getName();
    private static final String OPEN_API_CLASS_NAME = OpenAPI.class.getName();

    private OpenAPIConfiguration configuration;

    @Override
    public void setConfiguration(OpenAPIConfiguration openApiConfiguration) {
        this.configuration = openApiConfiguration;
    }

    @Override
    public Set<Class<?>> classes() {
        Set<Class<?>> discovered = new LinkedHashSet<>();
        if (configuration == null) {
            return discovered;
        }

        ClassLoader classLoader = resolveClassLoader();
        Set<String> explicitClasses = configuration.getResourceClasses();
        if (explicitClasses != null && !explicitClasses.isEmpty()) {
            for (String className : explicitClasses) {
                loadClass(className, classLoader, discovered);
            }
            return discovered;
        }

        Set<String> resourcePackages = configuration.getResourcePackages();
        if (resourcePackages == null || resourcePackages.isEmpty()) {
            return discovered;
        }

        ClassGraph classGraph = new ClassGraph()
            .overrideClassLoaders(classLoader)
            .enableClassInfo()
            .enableAnnotationInfo()
            .enableMethodInfo()
            .acceptPackages(resourcePackages.toArray(String[]::new));

        try (ScanResult scanResult = classGraph.scan()) {
            for (ClassInfo classInfo : scanResult.getClassesWithAnnotation(REST_CONTROLLER_ANNOTATION)) {
                if (isConcreteClass(classInfo)) {
                    loadClass(classInfo.getName(), classLoader, discovered);
                }
            }
            for (ClassInfo classInfo : scanResult.getAllClasses()) {
                if (!isConcreteClass(classInfo)) {
                    continue;
                }
                boolean providesOpenApi = classInfo.getMethodInfo().stream()
                    .anyMatch(method -> method.isPublic()
                        && method.getParameterInfo().length == 0
                        && OPEN_API_CLASS_NAME.equals(method.getTypeDescriptor().getResultType().toString()));
                if (providesOpenApi) {
                    loadClass(classInfo.getName(), classLoader, discovered);
                }
            }
        }

        return discovered;
    }

    @Override
    public Map<String, Object> resources() {
        return Collections.emptyMap();
    }

    private static boolean isConcreteClass(ClassInfo classInfo) {
        return !classInfo.isInterface() && !classInfo.isAbstract() && !classInfo.isAnnotation();
    }

    private static void loadClass(String className, ClassLoader classLoader, Set<Class<?>> target) {
        try {
            Class<?> clazz = Class.forName(className, false, classLoader);
            if (!clazz.isInterface() && !Modifier.isAbstract(clazz.getModifiers())) {
                target.add(clazz);
            }
        } catch (ClassNotFoundException | LinkageError ex) {
            LOG.warn("Failed to load class {} during OpenAPI scanning: {}", className, ex.getMessage());
        }
    }

    private ClassLoader resolveClassLoader() {
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        return tccl != null ? tccl : getClass().getClassLoader();
    }
}
