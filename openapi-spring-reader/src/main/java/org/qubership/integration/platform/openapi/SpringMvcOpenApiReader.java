package org.qubership.integration.platform.openapi;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.converter.ResolvedSchema;
import io.swagger.v3.core.util.AnnotationsUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.tags.Tags;
import io.swagger.v3.oas.integration.api.OpenAPIConfiguration;
import io.swagger.v3.oas.integration.api.OpenApiReader;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.multipart.MultipartFile;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

/**
 * Compile-time Swagger Core {@link OpenApiReader} that inspects Spring MVC {@code @RestController}
 * classes and Swagger v3 annotations directly from bytecode without starting a Spring context.
 */
public class SpringMvcOpenApiReader implements OpenApiReader {

    private static final Logger LOG = LoggerFactory.getLogger(SpringMvcOpenApiReader.class);
    private static final String SPRINGDOC_CUSTOMIZER_CLASS = "org.springdoc.core.customizers.OpenApiCustomizer";
    private static final String DEFAULT_MEDIA_TYPE = "*/*";
    private static final String APPLICATION_JSON = "application/json";
    private static final String MULTIPART_FORM_DATA = "multipart/form-data";
    private static final Set<String> IGNORED_PARAM_TYPE_NAMES = Set.of(
        "jakarta.servlet.http.HttpServletRequest",
        "jakarta.servlet.http.HttpServletResponse",
        "jakarta.servlet.http.HttpSession",
        "jakarta.servlet.ServletRequest",
        "jakarta.servlet.ServletResponse",
        "org.springframework.security.core.Authentication",
        "org.springframework.web.context.request.WebRequest",
        "org.springframework.web.context.request.NativeWebRequest",
        "org.springframework.web.context.request.ServletWebRequest",
        "org.springframework.web.util.UriComponentsBuilder",
        "org.springframework.ui.Model",
        "org.springframework.ui.ModelMap",
        "org.springframework.validation.Errors",
        "org.springframework.validation.BindingResult"
    );

    private OpenAPIConfiguration configuration;

    @Override
    public void setConfiguration(OpenAPIConfiguration openApiConfiguration) {
        this.configuration = openApiConfiguration;
    }

    @Override
    public OpenAPI read(Set<Class<?>> classes, Map<String, Object> resources) {
        boolean openapi31 = configuration != null && Boolean.TRUE.equals(configuration.isOpenAPI31());
        OpenAPI openAPI = initializeOpenApi(openapi31);
        List<Object> customizers = new ArrayList<>();

        List<Class<?>> sortedClasses = new ArrayList<>(classes);
        sortedClasses.sort(Comparator.comparing(Class::getName));

        for (Class<?> clazz : sortedClasses) {
            if (!clazz.isAnnotationPresent(RestController.class)) {
                applyOpenApiConfigClass(clazz, openAPI, customizers);
            }
        }

        if (openAPI.getComponents() == null) {
            openAPI.setComponents(new Components());
        }
        if (openAPI.getPaths() == null) {
            openAPI.setPaths(new Paths());
        }

        Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags = new LinkedHashMap<>();
        if (openAPI.getTags() != null) {
            for (io.swagger.v3.oas.models.tags.Tag existingTag : openAPI.getTags()) {
                if (existingTag.getName() != null) {
                    collectedTags.putIfAbsent(existingTag.getName(), existingTag);
                }
            }
        }

        for (Class<?> clazz : sortedClasses) {
            if (clazz.isAnnotationPresent(RestController.class)) {
                readController(clazz, openAPI, collectedTags, openapi31);
            }
        }

        if (!collectedTags.isEmpty()) {
            openAPI.setTags(new ArrayList<>(collectedTags.values()));
        }

        applyCustomizers(openAPI, customizers);
        deduplicateOperationIds(openAPI);
        normalizeSchemasForSpecVersion(openAPI, openapi31);
        sortOpenApi(openAPI);

        return openAPI;
    }

    private OpenAPI initializeOpenApi(boolean openapi31) {
        OpenAPI openAPI = configuration != null && configuration.getOpenAPI() != null
            ? configuration.getOpenAPI()
            : new OpenAPI();
        if (openapi31) {
            openAPI.specVersion(SpecVersion.V31);
            openAPI.setOpenapi("3.1.0");
        }
        return openAPI;
    }

    private void applyOpenApiConfigClass(Class<?> clazz, OpenAPI target, List<Object> customizers) {
        List<Method> openApiMethods = new ArrayList<>();
        List<Method> customizerMethods = new ArrayList<>();
        for (Method method : clazz.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers()) || method.getParameterCount() != 0) {
                continue;
            }
            if (OpenAPI.class.isAssignableFrom(method.getReturnType())) {
                openApiMethods.add(method);
            } else if (SPRINGDOC_CUSTOMIZER_CLASS.equals(method.getReturnType().getName())) {
                customizerMethods.add(method);
            }
        }
        if (openApiMethods.isEmpty() && customizerMethods.isEmpty()) {
            return;
        }

        Object instance = instantiateNoArg(clazz);
        if (instance == null) {
            return;
        }

        for (Method method : openApiMethods) {
            try {
                Object result = method.invoke(instance);
                if (result instanceof OpenAPI provided) {
                    mergeOpenApiMetadata(target, provided);
                }
            } catch (ReflectiveOperationException ex) {
                LOG.warn("Failed to invoke {}#{}: {}", clazz.getName(), method.getName(), ex.getMessage());
            }
        }

        customizerMethods.sort(Comparator.comparing(Method::getName));
        for (Method method : customizerMethods) {
            try {
                Object customizer = method.invoke(instance);
                if (customizer != null) {
                    customizers.add(customizer);
                }
            } catch (ReflectiveOperationException ex) {
                LOG.warn("Failed to invoke {}#{}: {}", clazz.getName(), method.getName(), ex.getMessage());
            }
        }
    }

    private static Object instantiateNoArg(Class<?> clazz) {
        try {
            Constructor<?> constructor = clazz.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException ex) {
            LOG.debug("Skipping {} because it has no accessible no-arg constructor", clazz.getName());
            return null;
        }
    }

    private static void mergeOpenApiMetadata(OpenAPI target, OpenAPI source) {
        if (target.getInfo() == null && source.getInfo() != null) {
            target.setInfo(source.getInfo());
        }
        if ((target.getServers() == null || target.getServers().isEmpty()) && source.getServers() != null) {
            target.setServers(new ArrayList<>(source.getServers()));
        }
        if ((target.getSecurity() == null || target.getSecurity().isEmpty()) && source.getSecurity() != null) {
            target.setSecurity(new ArrayList<>(source.getSecurity()));
        }
        if (source.getComponents() != null) {
            if (target.getComponents() == null) {
                target.setComponents(new Components());
            }
            if (source.getComponents().getSecuritySchemes() != null) {
                source.getComponents().getSecuritySchemes()
                    .forEach((name, scheme) -> target.getComponents().addSecuritySchemes(name, scheme));
            }
            if (source.getComponents().getSchemas() != null) {
                source.getComponents().getSchemas()
                    .forEach((name, schema) -> target.getComponents().addSchemas(name, schema));
            }
        }
        if (source.getTags() != null) {
            source.getTags().forEach(target::addTagsItem);
        }
    }

    private static void applyCustomizers(OpenAPI openAPI, List<Object> customizers) {
        for (Object customizer : customizers) {
            try {
                Method customise = customizer.getClass().getMethod("customise", OpenAPI.class);
                customise.setAccessible(true);
                customise.invoke(customizer, openAPI);
            } catch (ReflectiveOperationException ex) {
                LOG.warn("Failed to apply OpenApiCustomizer {}: {}", customizer.getClass().getName(), ex.getMessage());
            }
        }
    }

    private void readController(
        Class<?> controllerClass,
        OpenAPI openAPI,
        Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags,
        boolean openapi31
    ) {
        RequestMapping classMapping = AnnotatedElementUtils.findMergedAnnotation(controllerClass, RequestMapping.class);
        String[] classPaths = classMapping != null && classMapping.path().length > 0
            ? classMapping.path()
            : new String[]{""};
        String[] classProduces = classMapping != null ? classMapping.produces() : new String[0];
        String[] classConsumes = classMapping != null ? classMapping.consumes() : new String[0];

        List<String> controllerTagNames = collectTags(controllerClass, collectedTags);
        if (controllerTagNames.isEmpty()) {
            String fallbackTag = toKebabCase(controllerClass.getSimpleName());
            controllerTagNames.add(fallbackTag);
        }

        List<Method> methods = Arrays.stream(ReflectionUtils.getUniqueDeclaredMethods(controllerClass))
            .filter(m -> m.getDeclaringClass() != Object.class
                && !Modifier.isPrivate(m.getModifiers())
                && !Modifier.isStatic(m.getModifiers())
                && !m.isBridge()
                && !m.isSynthetic())
            .sorted(Comparator.comparing(Method::getName).thenComparingInt(Method::getParameterCount))
            .toList();

        for (Method method : methods) {
            RequestMapping methodMapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
            if (methodMapping == null) {
                continue;
            }
            Operation operationAnn = AnnotatedElementUtils.findMergedAnnotation(method, Operation.class);
            if (operationAnn != null && operationAnn.hidden()) {
                continue;
            }

            RequestMethod[] httpMethods = methodMapping.method().length > 0
                ? methodMapping.method()
                : new RequestMethod[]{RequestMethod.GET};
            String[] methodPaths = methodMapping.path().length > 0
                ? methodMapping.path()
                : new String[]{""};
            String[] methodProduces = methodMapping.produces();
            String[] methodConsumes = methodMapping.consumes();

            for (String basePath : classPaths) {
                for (String subPath : methodPaths) {
                    String fullPath = combinePaths(basePath, subPath);
                    for (RequestMethod requestMethod : httpMethods) {
                        PathItem.HttpMethod httpMethod = toHttpMethod(requestMethod);
                        if (httpMethod == null) {
                            continue;
                        }
                        io.swagger.v3.oas.models.Operation operation = buildOperation(
                            controllerClass,
                            method,
                            operationAnn,
                            controllerTagNames,
                            collectedTags,
                            classProduces,
                            methodProduces,
                            classConsumes,
                            methodConsumes,
                            openAPI.getComponents(),
                            openapi31
                        );
                        PathItem pathItem = openAPI.getPaths().computeIfAbsent(fullPath, ignored -> new PathItem());
                        pathItem.operation(httpMethod, operation);
                    }
                }
            }
        }
    }

    private io.swagger.v3.oas.models.Operation buildOperation(
        Class<?> controllerClass,
        Method method,
        Operation operationAnn,
        List<String> controllerTagNames,
        Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags,
        String[] classProduces,
        String[] methodProduces,
        String[] classConsumes,
        String[] methodConsumes,
        Components components,
        boolean openapi31
    ) {
        io.swagger.v3.oas.models.Operation operation = new io.swagger.v3.oas.models.Operation();
        String baseOperationId = operationAnn != null && !operationAnn.operationId().isBlank()
            ? operationAnn.operationId()
            : method.getName();
        operation.setOperationId(baseOperationId);

        if (operationAnn != null) {
            if (!operationAnn.summary().isBlank()) {
                operation.setSummary(operationAnn.summary());
            }
            if (!operationAnn.description().isBlank()) {
                operation.setDescription(operationAnn.description());
            }
            if (operationAnn.deprecated()) {
                operation.setDeprecated(true);
            }
            if (operationAnn.extensions().length > 0) {
                Map<String, Object> extensions = AnnotationsUtils.getExtensions(openapi31, operationAnn.extensions());
                if (extensions != null && !extensions.isEmpty()) {
                    extensions.forEach(operation::addExtension);
                }
            }
        }
        if (method.isAnnotationPresent(Deprecated.class) || controllerClass.isAnnotationPresent(Deprecated.class)) {
            operation.setDeprecated(true);
        }

        List<String> methodTags = collectMethodTags(method, operationAnn, controllerTagNames, collectedTags);
        if (!methodTags.isEmpty()) {
            operation.setTags(methodTags);
        }

        applyExplicitRequestBody(operation, operationAnn, classConsumes, methodConsumes, components, openapi31);
        readMethodParameters(operation, method, classConsumes, methodConsumes, components, openapi31);
        readOperationParameters(operation, operationAnn, components, openapi31);
        readResponses(operation, method, operationAnn, classProduces, methodProduces, components, openapi31);

        return operation;
    }

    private void applyExplicitRequestBody(
        io.swagger.v3.oas.models.Operation operation,
        Operation operationAnn,
        String[] classConsumes,
        String[] methodConsumes,
        Components components,
        boolean openapi31
    ) {
        if (operationAnn == null) {
            return;
        }
        io.swagger.v3.oas.annotations.parameters.RequestBody rbAnn = operationAnn.requestBody();
        if (isEmptyRequestBodyAnnotation(rbAnn)) {
            return;
        }

        RequestBody requestBody = new RequestBody();
        if (!rbAnn.description().isBlank()) {
            requestBody.setDescription(rbAnn.description());
        }
        if (rbAnn.required()) {
            requestBody.setRequired(true);
        }
        if (!rbAnn.ref().isBlank()) {
            requestBody.set$ref(rbAnn.ref());
        }
        if (rbAnn.extensions().length > 0) {
            Map<String, Object> extensions = AnnotationsUtils.getExtensions(openapi31, rbAnn.extensions());
            if (extensions != null && !extensions.isEmpty()) {
                extensions.forEach(requestBody::addExtension);
            }
        }
        if (rbAnn.content().length > 0) {
            AnnotationsUtils.getContent(rbAnn.content(), classConsumes, methodConsumes, null, components, null, openapi31)
                .ifPresent(requestBody::setContent);
        }
        operation.setRequestBody(requestBody);
    }

    private void readMethodParameters(
        io.swagger.v3.oas.models.Operation operation,
        Method method,
        String[] classConsumes,
        String[] methodConsumes,
        Components components,
        boolean openapi31
    ) {
        java.lang.reflect.Parameter[] parameters = method.getParameters();
        String[] effectiveConsumes = methodConsumes.length > 0 ? methodConsumes : classConsumes;
        String defaultRequestMediaType = effectiveConsumes.length > 0 ? effectiveConsumes[0] : APPLICATION_JSON;
        List<java.lang.reflect.Parameter> multipartParams = new ArrayList<>();

        for (java.lang.reflect.Parameter param : parameters) {
            Parameter swaggerParam = AnnotatedElementUtils.findMergedAnnotation(param, Parameter.class);
            if (swaggerParam != null && swaggerParam.hidden()) {
                continue;
            }
            if (isIgnoredParameterType(param.getType())) {
                continue;
            }

            org.springframework.web.bind.annotation.RequestBody springBody =
                AnnotatedElementUtils.findMergedAnnotation(param, org.springframework.web.bind.annotation.RequestBody.class);
            if (springBody != null) {
                if (operation.getRequestBody() == null) {
                    RequestBody requestBody = buildSpringRequestBody(
                        param, springBody, swaggerParam, defaultRequestMediaType, components, openapi31);
                    operation.setRequestBody(requestBody);
                }
                continue;
            }

            if (isMultipartType(param.getType(), param.getParameterizedType())) {
                multipartParams.add(param);
                continue;
            }

            PathVariable pathVariable = AnnotatedElementUtils.findMergedAnnotation(param, PathVariable.class);
            if (pathVariable != null) {
                String name = firstNonBlank(pathVariable.name(), pathVariable.value(),
                    swaggerParam != null ? swaggerParam.name() : null, param.getName());
                io.swagger.v3.oas.models.parameters.Parameter oasParam = buildParameter(
                    "path", name, pathVariable.required(), null, param, swaggerParam, components, openapi31);
                operation.addParametersItem(oasParam);
                continue;
            }

            RequestHeader requestHeader = AnnotatedElementUtils.findMergedAnnotation(param, RequestHeader.class);
            if (requestHeader != null) {
                String name = firstNonBlank(requestHeader.name(), requestHeader.value(),
                    swaggerParam != null ? swaggerParam.name() : null, param.getName());
                String defaultValue = normalizeDefaultValue(requestHeader.defaultValue());
                boolean required = requestHeader.required() && defaultValue == null;
                io.swagger.v3.oas.models.parameters.Parameter oasParam = buildParameter(
                    "header", name, required, defaultValue, param, swaggerParam, components, openapi31);
                operation.addParametersItem(oasParam);
                continue;
            }

            RequestParam requestParam = AnnotatedElementUtils.findMergedAnnotation(param, RequestParam.class);
            if (requestParam != null) {
                String name = firstNonBlank(requestParam.name(), requestParam.value(),
                    swaggerParam != null ? swaggerParam.name() : null, param.getName());
                String defaultValue = normalizeDefaultValue(requestParam.defaultValue());
                boolean required = requestParam.required() && defaultValue == null;
                io.swagger.v3.oas.models.parameters.Parameter oasParam = buildParameter(
                    "query", name, required, defaultValue, param, swaggerParam, components, openapi31);
                operation.addParametersItem(oasParam);
            }
        }

        if (operation.getRequestBody() == null && !multipartParams.isEmpty()) {
            operation.setRequestBody(buildFallbackMultipartRequestBody(multipartParams));
        }
    }

    private RequestBody buildSpringRequestBody(
        java.lang.reflect.Parameter param,
        org.springframework.web.bind.annotation.RequestBody springBody,
        Parameter swaggerParam,
        String mediaTypeName,
        Components components,
        boolean openapi31
    ) {
        Schema<?> schema = resolveSchema(param.getParameterizedType(), param.getAnnotations(), components, openapi31);
        if (swaggerParam != null && !swaggerParam.description().isBlank() && schema != null && schema.get$ref() == null) {
            schema.setDescription(swaggerParam.description());
        }

        RequestBody requestBody = new RequestBody();
        requestBody.setRequired(springBody.required());
        if (swaggerParam != null && !swaggerParam.description().isBlank() && schema != null && schema.get$ref() != null) {
            requestBody.setDescription(swaggerParam.description());
        }
        MediaType mediaType = new MediaType().schema(schema);
        Content content = new Content().addMediaType(mediaTypeName, mediaType);
        requestBody.setContent(content);
        return requestBody;
    }

    private static RequestBody buildFallbackMultipartRequestBody(List<java.lang.reflect.Parameter> multipartParams) {
        Schema<?> objectSchema = new Schema<>().type("object");
        List<String> requiredProps = new ArrayList<>();
        for (java.lang.reflect.Parameter param : multipartParams) {
            RequestParam reqParam = AnnotatedElementUtils.findMergedAnnotation(param, RequestParam.class);
            Parameter swaggerParam = AnnotatedElementUtils.findMergedAnnotation(param, Parameter.class);
            String name = firstNonBlank(
                reqParam != null ? reqParam.name() : null,
                reqParam != null ? reqParam.value() : null,
                swaggerParam != null ? swaggerParam.name() : null,
                param.getName()
            );
            Schema<?> fileSchema = new Schema<>().type("string").format("binary");
            Schema<?> propSchema = param.getType().isArray() || Collection.class.isAssignableFrom(param.getType())
                ? new Schema<>().type("array").items(fileSchema)
                : fileSchema;
            if (swaggerParam != null && !swaggerParam.description().isBlank()) {
                propSchema.setDescription(swaggerParam.description());
            }
            objectSchema.addProperty(name, propSchema);
            if (reqParam == null || reqParam.required()) {
                requiredProps.add(name);
            }
        }
        if (!requiredProps.isEmpty()) {
            objectSchema.setRequired(requiredProps);
        }
        return new RequestBody()
            .required(!requiredProps.isEmpty())
            .content(new Content().addMediaType(MULTIPART_FORM_DATA, new MediaType().schema(objectSchema)));
    }

    private io.swagger.v3.oas.models.parameters.Parameter buildParameter(
        String in,
        String name,
        boolean required,
        String defaultValue,
        java.lang.reflect.Parameter param,
        Parameter swaggerParam,
        Components components,
        boolean openapi31
    ) {
        io.swagger.v3.oas.models.parameters.Parameter oasParam = new io.swagger.v3.oas.models.parameters.Parameter();
        oasParam.setIn(in);
        oasParam.setName(name);
        oasParam.setRequired(required);

        if (swaggerParam != null) {
            if (!swaggerParam.description().isBlank()) {
                oasParam.setDescription(swaggerParam.description());
            }
            if (!swaggerParam.example().isBlank()) {
                oasParam.setExample(swaggerParam.example());
            }
            if (swaggerParam.deprecated()) {
                oasParam.setDeprecated(true);
            }
            if (swaggerParam.extensions().length > 0) {
                Map<String, Object> extensions = AnnotationsUtils.getExtensions(openapi31, swaggerParam.extensions());
                if (extensions != null && !extensions.isEmpty()) {
                    extensions.forEach(oasParam::addExtension);
                }
            }
        }

        Schema<?> schema = resolveParameterSchema(param, swaggerParam, components, openapi31);
        if (schema != null && defaultValue != null) {
            schema.setDefault(coerceDefaultValue(defaultValue, param.getType()));
        }
        oasParam.setSchema(schema);
        return oasParam;
    }

    private Schema<?> resolveParameterSchema(
        java.lang.reflect.Parameter param,
        Parameter swaggerParam,
        Components components,
        boolean openapi31
    ) {
        if (swaggerParam != null
            && (AnnotationsUtils.hasSchemaAnnotation(swaggerParam.schema())
                || AnnotationsUtils.hasArrayAnnotation(swaggerParam.array()))) {
            Optional<? extends Schema> annotated = AnnotationsUtils.getSchema(
                swaggerParam.schema(), swaggerParam.array(), false, param.getType(), components, null, openapi31);
            if (annotated.isPresent()) {
                return annotated.get();
            }
        }
        return resolveSchema(param.getParameterizedType(), param.getAnnotations(), components, openapi31);
    }

    private void readOperationParameters(
        io.swagger.v3.oas.models.Operation operation,
        Operation operationAnn,
        Components components,
        boolean openapi31
    ) {
        if (operationAnn == null || operationAnn.parameters().length == 0) {
            return;
        }
        for (Parameter paramAnn : operationAnn.parameters()) {
            if (paramAnn.hidden() || paramAnn.name().isBlank()) {
                continue;
            }
            String in = paramAnn.in() != null && !paramAnn.in().toString().isBlank()
                ? paramAnn.in().toString()
                : "query";
            boolean exists = operation.getParameters() != null
                && operation.getParameters().stream()
                    .anyMatch(p -> paramAnn.name().equals(p.getName()) && in.equals(p.getIn()));
            if (exists) {
                continue;
            }
            io.swagger.v3.oas.models.parameters.Parameter oasParam = new io.swagger.v3.oas.models.parameters.Parameter()
                .name(paramAnn.name())
                .in(in)
                .required(paramAnn.required());
            if (!paramAnn.description().isBlank()) {
                oasParam.setDescription(paramAnn.description());
            }
            if (AnnotationsUtils.hasSchemaAnnotation(paramAnn.schema())
                || AnnotationsUtils.hasArrayAnnotation(paramAnn.array())) {
                AnnotationsUtils.getSchema(
                        paramAnn.schema(), paramAnn.array(), false, String.class, components, null, openapi31)
                    .ifPresent(oasParam::setSchema);
            }
            operation.addParametersItem(oasParam);
        }
    }

    private void readResponses(
        io.swagger.v3.oas.models.Operation operation,
        Method method,
        Operation operationAnn,
        String[] classProduces,
        String[] methodProduces,
        Components components,
        boolean openapi31
    ) {
        io.swagger.v3.oas.models.responses.ApiResponses responses = new io.swagger.v3.oas.models.responses.ApiResponses();
        List<ApiResponse> declared = new ArrayList<>();
        if (operationAnn != null && operationAnn.responses().length > 0) {
            declared.addAll(Arrays.asList(operationAnn.responses()));
        }
        ApiResponse direct = method.getAnnotation(ApiResponse.class);
        if (direct != null) {
            declared.add(direct);
        }
        ApiResponses container = method.getAnnotation(ApiResponses.class);
        if (container != null) {
            declared.addAll(Arrays.asList(container.value()));
        }

        String[] effectiveProduces = methodProduces.length > 0 ? methodProduces : classProduces;
        String[] defaultMediaTypes = effectiveProduces.length > 0 ? effectiveProduces : new String[]{DEFAULT_MEDIA_TYPE};

        for (ApiResponse respAnn : declared) {
            String code = respAnn.responseCode().isBlank() ? "default" : respAnn.responseCode();
            io.swagger.v3.oas.models.responses.ApiResponse oasResp = new io.swagger.v3.oas.models.responses.ApiResponse();
            if (!respAnn.description().isBlank()) {
                oasResp.setDescription(respAnn.description());
            }
            if (!respAnn.ref().isBlank()) {
                oasResp.set$ref(respAnn.ref());
            }
            if (respAnn.extensions().length > 0) {
                Map<String, Object> extensions = AnnotationsUtils.getExtensions(openapi31, respAnn.extensions());
                if (extensions != null && !extensions.isEmpty()) {
                    extensions.forEach(oasResp::addExtension);
                }
            }
            if (respAnn.headers().length > 0) {
                AnnotationsUtils.getHeaders(respAnn.headers(), null, openapi31)
                    .ifPresent(headers -> headers.forEach((k, v) -> oasResp.addHeaderObject(k, (Header) v)));
            }
            if (respAnn.content().length > 0 && !isAllEmptyContent(respAnn.content())) {
                AnnotationsUtils.getContent(
                        respAnn.content(), classProduces, methodProduces, null, components, null, openapi31)
                    .ifPresent(oasResp::setContent);
            }
            responses.addApiResponse(code, oasResp);
        }

        boolean has2xx = responses.keySet().stream().anyMatch(code -> code.startsWith("2"));
        if (!has2xx) {
            io.swagger.v3.oas.models.responses.ApiResponse ok = new io.swagger.v3.oas.models.responses.ApiResponse()
                .description("OK");
            Type bodyType = unwrapReturnType(method.getGenericReturnType());
            if (!isVoidType(bodyType)) {
                Schema<?> schema = resolveSchema(bodyType, method.getAnnotations(), components, openapi31);
                Content content = new Content();
                for (String mt : defaultMediaTypes) {
                    content.addMediaType(mt, new MediaType().schema(schema));
                }
                ok.setContent(content);
            }
            responses.addApiResponse("200", ok);
        }

        operation.setResponses(responses);
    }

    private Schema<?> resolveSchema(Type type, Annotation[] annotations, Components components, boolean openapi31) {
        if (type == null || type == Object.class || type instanceof WildcardType) {
            return new Schema<>().type("object");
        }
        AnnotatedType annotatedType = new AnnotatedType(type)
            .resolveAsRef(true)
            .ctxAnnotations(annotations);
        ResolvedSchema resolved = ModelConverters.getInstance(openapi31).resolveAsResolvedSchema(annotatedType);
        if (resolved == null) {
            return new Schema<>().type("object");
        }
        if (resolved.referencedSchemas != null) {
            resolved.referencedSchemas.forEach((name, refSchema) -> {
                if (components.getSchemas() == null || !components.getSchemas().containsKey(name)) {
                    components.addSchemas(name, refSchema);
                }
            });
        }
        return resolved.schema != null ? resolved.schema : new Schema<>().type("object");
    }

    private List<String> collectTags(
        Class<?> controllerClass,
        Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags
    ) {
        List<String> names = new ArrayList<>();
        Set<Tag> annotations = new LinkedHashSet<>();
        Tag single = controllerClass.getAnnotation(Tag.class);
        if (single != null) {
            annotations.add(single);
        }
        Tags multi = controllerClass.getAnnotation(Tags.class);
        if (multi != null) {
            annotations.addAll(Arrays.asList(multi.value()));
        }
        for (Tag tagAnn : annotations) {
            if (!tagAnn.name().isBlank()) {
                names.add(tagAnn.name());
                registerTag(tagAnn, collectedTags);
            }
        }
        return names;
    }

    private List<String> collectMethodTags(
        Method method,
        Operation operationAnn,
        List<String> controllerTagNames,
        Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags
    ) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (operationAnn != null && operationAnn.tags().length > 0) {
            for (String tag : operationAnn.tags()) {
                if (!tag.isBlank()) {
                    names.add(tag);
                }
            }
        }
        Tag single = method.getAnnotation(Tag.class);
        if (single != null && !single.name().isBlank()) {
            names.add(single.name());
            registerTag(single, collectedTags);
        }
        Tags multi = method.getAnnotation(Tags.class);
        if (multi != null) {
            for (Tag tagAnn : multi.value()) {
                if (!tagAnn.name().isBlank()) {
                    names.add(tagAnn.name());
                    registerTag(tagAnn, collectedTags);
                }
            }
        }
        if (names.isEmpty()) {
            names.addAll(controllerTagNames);
        }
        return new ArrayList<>(names);
    }

    private static void registerTag(Tag tagAnn, Map<String, io.swagger.v3.oas.models.tags.Tag> collectedTags) {
        io.swagger.v3.oas.models.tags.Tag model = collectedTags.computeIfAbsent(
            tagAnn.name(),
            name -> new io.swagger.v3.oas.models.tags.Tag().name(name)
        );
        if (!tagAnn.description().isBlank() && (model.getDescription() == null || model.getDescription().isBlank())) {
            model.setDescription(tagAnn.description());
        }
    }

    private static void deduplicateOperationIds(OpenAPI openAPI) {
        if (openAPI.getPaths() == null) {
            return;
        }
        Map<String, Integer> seen = new HashMap<>();
        List<String> sortedPaths = new ArrayList<>(openAPI.getPaths().keySet());
        sortedPaths.sort(Comparator.naturalOrder());
        for (String path : sortedPaths) {
            PathItem pathItem = openAPI.getPaths().get(path);
            if (pathItem == null) {
                continue;
            }
            for (io.swagger.v3.oas.models.Operation operation : pathItem.readOperations()) {
                String id = operation.getOperationId();
                if (id == null || id.isBlank()) {
                    continue;
                }
                int count = seen.getOrDefault(id, 0);
                if (count > 0) {
                    operation.setOperationId(id + "_" + count);
                }
                seen.put(id, count + 1);
            }
        }
    }

    private static void normalizeSchemasForSpecVersion(OpenAPI openAPI, boolean openapi31) {
        if (!openapi31) {
            return;
        }
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (openAPI.getComponents() != null && openAPI.getComponents().getSchemas() != null) {
            openAPI.getComponents().getSchemas().values().forEach(s -> normalizeSchema(s, visited));
        }
        if (openAPI.getPaths() != null) {
            for (PathItem pathItem : openAPI.getPaths().values()) {
                for (io.swagger.v3.oas.models.Operation op : pathItem.readOperations()) {
                    if (op.getParameters() != null) {
                        op.getParameters().forEach(p -> normalizeSchema(p.getSchema(), visited));
                    }
                    if (op.getRequestBody() != null && op.getRequestBody().getContent() != null) {
                        op.getRequestBody().getContent().values()
                            .forEach(mt -> normalizeSchema(mt.getSchema(), visited));
                    }
                    if (op.getResponses() != null) {
                        op.getResponses().values().forEach(resp -> {
                            if (resp.getContent() != null) {
                                resp.getContent().values().forEach(mt -> normalizeSchema(mt.getSchema(), visited));
                            }
                        });
                    }
                }
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void normalizeSchema(Schema<?> schema, Set<Schema<?>> visited) {
        if (schema == null || !visited.add(schema)) {
            return;
        }
        schema.setSpecVersion(SpecVersion.V31);
        if (schema.getType() != null && (schema.getTypes() == null || schema.getTypes().isEmpty())) {
            schema.addType(schema.getType());
        } else if (schema.getType() == null && schema.getTypes() != null && schema.getTypes().size() == 1) {
            schema.setType(schema.getTypes().iterator().next());
        }
        if (schema.getItems() != null) {
            normalizeSchema(schema.getItems(), visited);
        }
        if (schema.getProperties() != null) {
            for (Object prop : schema.getProperties().values()) {
                if (prop instanceof Schema<?> propSchema) {
                    normalizeSchema(propSchema, visited);
                }
            }
        }
        if (schema.getAdditionalProperties() instanceof Schema<?> addPropsSchema) {
            normalizeSchema(addPropsSchema, visited);
        }
        if (schema.getAllOf() != null) {
            for (Schema sub : schema.getAllOf()) {
                normalizeSchema(sub, visited);
            }
        }
        if (schema.getAnyOf() != null) {
            for (Schema sub : schema.getAnyOf()) {
                normalizeSchema(sub, visited);
            }
        }
        if (schema.getOneOf() != null) {
            for (Schema sub : schema.getOneOf()) {
                normalizeSchema(sub, visited);
            }
        }
        if (schema.getContentSchema() != null) {
            normalizeSchema(schema.getContentSchema(), visited);
        }
    }

    private static void sortOpenApi(OpenAPI openAPI) {
        if (openAPI.getPaths() != null && !openAPI.getPaths().isEmpty()) {
            Paths sortedPaths = new Paths();
            new TreeMap<>(openAPI.getPaths()).forEach(sortedPaths::addPathItem);
            openAPI.setPaths(sortedPaths);
        }
        if (openAPI.getComponents() != null) {
            if (openAPI.getComponents().getSchemas() != null && !openAPI.getComponents().getSchemas().isEmpty()) {
                openAPI.getComponents().setSchemas(new TreeMap<>(openAPI.getComponents().getSchemas()));
            }
            if (openAPI.getComponents().getSecuritySchemes() != null
                && !openAPI.getComponents().getSecuritySchemes().isEmpty()) {
                openAPI.getComponents().setSecuritySchemes(
                    new TreeMap<String, SecurityScheme>(openAPI.getComponents().getSecuritySchemes()));
            }
        }
    }

    private static Type unwrapReturnType(Type type) {
        if (type instanceof ParameterizedType parameterized) {
            Type raw = parameterized.getRawType();
            if (raw instanceof Class<?> rawClass
                && (ResponseEntity.class.isAssignableFrom(rawClass)
                    || HttpEntity.class.isAssignableFrom(rawClass)
                    || Optional.class.isAssignableFrom(rawClass)
                    || CompletableFuture.class.isAssignableFrom(rawClass))) {
                Type[] args = parameterized.getActualTypeArguments();
                return args.length == 1 ? unwrapReturnType(args[0]) : Object.class;
            }
        }
        if (type instanceof Class<?> rawClass
            && (ResponseEntity.class.isAssignableFrom(rawClass) || HttpEntity.class.isAssignableFrom(rawClass))) {
            return Object.class;
        }
        return type;
    }

    private static boolean isVoidType(Type type) {
        return type == null || type == void.class || type == Void.class;
    }

    private static boolean isIgnoredParameterType(Class<?> type) {
        return Principal.class.isAssignableFrom(type)
            || HttpHeaders.class.isAssignableFrom(type)
            || Locale.class.equals(type)
            || IGNORED_PARAM_TYPE_NAMES.contains(type.getName());
    }

    private static boolean isMultipartType(Class<?> rawType, Type genericType) {
        if (MultipartFile.class.isAssignableFrom(rawType)) {
            return true;
        }
        if (rawType.isArray() && MultipartFile.class.isAssignableFrom(rawType.getComponentType())) {
            return true;
        }
        if (Collection.class.isAssignableFrom(rawType) && genericType instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            return args.length == 1
                && args[0] instanceof Class<?> elemClass
                && MultipartFile.class.isAssignableFrom(elemClass);
        }
        return false;
    }

    private static boolean isEmptyRequestBodyAnnotation(io.swagger.v3.oas.annotations.parameters.RequestBody rbAnn) {
        return rbAnn == null
            || (rbAnn.description().isBlank()
                && !rbAnn.required()
                && rbAnn.ref().isBlank()
                && rbAnn.content().length == 0
                && rbAnn.extensions().length == 0);
    }

    private static boolean isAllEmptyContent(io.swagger.v3.oas.annotations.media.Content[] contents) {
        for (io.swagger.v3.oas.annotations.media.Content content : contents) {
            if (!content.mediaType().isBlank()
                || content.schemaProperties().length > 0
                || content.examples().length > 0
                || content.encoding().length > 0
                || AnnotationsUtils.hasSchemaAnnotation(content.schema())
                || AnnotationsUtils.hasArrayAnnotation(content.array())) {
                return false;
            }
        }
        return true;
    }

    private static PathItem.HttpMethod toHttpMethod(RequestMethod requestMethod) {
        return switch (requestMethod) {
            case GET -> PathItem.HttpMethod.GET;
            case HEAD -> PathItem.HttpMethod.HEAD;
            case POST -> PathItem.HttpMethod.POST;
            case PUT -> PathItem.HttpMethod.PUT;
            case PATCH -> PathItem.HttpMethod.PATCH;
            case DELETE -> PathItem.HttpMethod.DELETE;
            case OPTIONS -> PathItem.HttpMethod.OPTIONS;
            case TRACE -> PathItem.HttpMethod.TRACE;
        };
    }

    private static String combinePaths(String basePath, String subPath) {
        String normalizedBase = basePath == null ? "" : basePath.trim();
        String normalizedSub = subPath == null ? "" : subPath.trim();
        String combined;
        if (normalizedBase.isEmpty()) {
            combined = normalizedSub;
        } else if (normalizedSub.isEmpty()) {
            combined = normalizedBase;
        } else if (normalizedBase.endsWith("/") && normalizedSub.startsWith("/")) {
            combined = normalizedBase + normalizedSub.substring(1);
        } else if (!normalizedBase.endsWith("/") && !normalizedSub.startsWith("/")) {
            combined = normalizedBase + "/" + normalizedSub;
        } else {
            combined = normalizedBase + normalizedSub;
        }
        if (combined.isEmpty()) {
            return "/";
        }
        if (!combined.startsWith("/")) {
            combined = "/" + combined;
        }
        if (combined.length() > 1 && combined.endsWith("/")) {
            combined = combined.substring(0, combined.length() - 1);
        }
        return combined;
    }

    private static String normalizeDefaultValue(String value) {
        if (value == null || ValueConstants.DEFAULT_NONE.equals(value)) {
            return null;
        }
        return value;
    }

    private static Object coerceDefaultValue(String value, Class<?> targetType) {
        if (targetType == boolean.class || targetType == Boolean.class) {
            return Boolean.parseBoolean(value);
        }
        if (targetType == int.class || targetType == Integer.class) {
            try {
                return Integer.valueOf(value);
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        if (targetType == long.class || targetType == Long.class) {
            try {
                return Long.valueOf(value);
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        return value;
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return "";
    }

    private static String toKebabCase(String camelCase) {
        return camelCase.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }
}
