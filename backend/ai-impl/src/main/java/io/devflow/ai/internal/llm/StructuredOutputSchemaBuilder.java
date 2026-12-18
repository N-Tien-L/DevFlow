package io.devflow.ai.internal.llm;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.openai.api.ResponseFormat;

/**
 * Builds and caches normalized OpenAI-compatible {@link ResponseFormat.Type#JSON_SCHEMA} definitions
 * from Spring AI's {@link QuietBeanOutputConverter} (T-081 D2).
 *
 * <p>Strips meta-schema keywords ({@code $schema}, {@code $id}, {@code $comment}), enforces
 * {@code additionalProperties: false} and complete {@code required} arrays on closed object schemas,
 * converts {@code @Nullable} record components into nullable type unions (or {@code anyOf} for
 * {@code $ref} nodes), and marks {@code strict = true} only when the schema is strict-compatible.
 * Schema generation runs outside any {@link ConcurrentHashMap} bucket lock so Java 21 virtual
 * threads cannot pin carriers.
 */
final class StructuredOutputSchemaBuilder {

    private static final int MAX_SCHEMA_NAME_LENGTH = 64;
    private static final String DEFAULT_SCHEMA_NAME = "structured_output";
    private static final String DEFS_PREFIX = "#/$defs/";
    private static final String DEFINITIONS_PREFIX = "#/definitions/";
    private static final List<String> COMBINATORS = List.of("anyOf", "oneOf", "allOf");

    private final ConcurrentHashMap<Class<?>, Optional<ResponseFormat>> cache = new ConcurrentHashMap<>();

    /**
     * Returns a cached immutable {@link ResponseFormat} for {@code type}, or {@code null} when
     * schema generation fails or does not yield a root JSON object schema.
     */
    ResponseFormat forType(Class<?> type) {
        Objects.requireNonNull(type, "type");
        Optional<ResponseFormat> cached = cache.get(type);
        if (cached != null) {
            return cached.orElse(null);
        }
        Optional<ResponseFormat> built = Optional.ofNullable(build(type));
        Optional<ResponseFormat> existing = cache.putIfAbsent(type, built);
        return (existing != null ? existing : built).orElse(null);
    }

    private ResponseFormat build(Class<?> type) {
        Map<String, Object> raw;
        try {
            raw = new QuietBeanOutputConverter<>(type).getJsonSchemaMap();
        } catch (RuntimeException unreadable) {
            return null;
        }
        return buildFromRaw(type, raw);
    }

    ResponseFormat buildFromRaw(Class<?> type, Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (!isType(raw.get("type"), "object") && !(raw.get("properties") instanceof Map<?, ?>)) {
            return null;
        }

        Map<String, Object> root = deepCopyMap(raw);
        NormalizeContext ctx = new NormalizeContext();
        ctx.registerDefContainer(DEFS_PREFIX, root.get("$defs"));
        ctx.registerDefContainer(DEFINITIONS_PREFIX, root.get("definitions"));
        normalizeNode(root, type, ctx);
        ctx.drainDefs(this);

        ResponseFormat.JsonSchema jsonSchema = ResponseFormat.JsonSchema.builder()
                .name(toSchemaName(type))
                .schema(freezeMap(root))
                .strict(ctx.strict)
                .build();
        return ResponseFormat.builder()
                .type(ResponseFormat.Type.JSON_SCHEMA)
                .jsonSchema(jsonSchema)
                .build();
    }

    private void normalizeNode(Map<String, Object> node, Type javaType, NormalizeContext ctx) {
        node.remove("$schema");
        node.remove("$id");
        node.remove("$comment");

        if (node.containsKey("oneOf") || node.containsKey("allOf") || node.containsKey("not")
                || node.containsKey("patternProperties") || isEmptySchema(node)) {
            ctx.strict = false;
        }

        Class<?> rawClass = rawClass(javaType);
        boolean enteredRecord = false;
        if (rawClass != null && rawClass.isRecord()) {
            enteredRecord = ctx.activeTypes.add(rawClass);
            if (!enteredRecord) {
                rawClass = null;
            }
        }

        try {
            Object refObj = node.get("$ref");
            if (refObj != null) {
                if (node.size() > 1) {
                    ctx.strict = false;
                }
                if (refObj instanceof String ref && javaType != null) {
                    ctx.bindDefType(ref, javaType);
                }
            }

            Object additionalProps = node.get("additionalProperties");
            boolean hasSchemaAdditionalProps = additionalProps instanceof Map<?, ?>;
            boolean allowsAdditionalProps = Boolean.TRUE.equals(additionalProps);
            if (hasSchemaAdditionalProps || allowsAdditionalProps) {
                ctx.strict = false;
                if (hasSchemaAdditionalProps) {
                    normalizeNode(asStringMap(additionalProps), mapValueType(javaType), ctx);
                }
            }

            boolean isMapType = rawClass != null && Map.class.isAssignableFrom(rawClass);
            boolean hasProperties = node.get("properties") instanceof Map<?, ?>;
            boolean isObjectType = isType(node.get("type"), "object");
            if (isObjectType || hasProperties) {
                if (isMapType) {
                    ctx.strict = false;
                }
                if (hasProperties) {
                    Map<String, Object> props = asStringMap(node.get("properties"));
                    if (props.isEmpty()) {
                        ctx.strict = false;
                    } else if (!hasSchemaAdditionalProps && !allowsAdditionalProps && !isMapType) {
                        node.put("additionalProperties", Boolean.FALSE);
                    }
                    Map<String, RecordComponentInfo> components = recordComponents(rawClass);
                    if (!props.isEmpty() && !components.isEmpty()) {
                        props = orderPropertiesByDeclaration(props, rawClass);
                        node.put("properties", props);
                    }
                    List<Object> required = new ArrayList<>(props.size());
                    for (Map.Entry<String, Object> entry : props.entrySet()) {
                        required.add(entry.getKey());
                        if (entry.getValue() instanceof Map<?, ?>) {
                            Map<String, Object> propSchema = asStringMap(entry.getValue());
                            RecordComponentInfo info = components.get(entry.getKey());
                            normalizeNode(propSchema, info == null ? null : info.genericType(), ctx);
                            if (info != null && info.nullable()) {
                                makeNullable(propSchema);
                            }
                        }
                    }
                    if (!props.isEmpty()) {
                        node.put("required", required);
                    }
                } else {
                    ctx.strict = false;
                }
            }

            Object items = node.get("items");
            if (items instanceof Map<?, ?>) {
                normalizeNode(asStringMap(items), collectionElementType(javaType), ctx);
            } else if (items instanceof List<?> itemList) {
                for (Object item : itemList) {
                    if (item instanceof Map<?, ?>) {
                        normalizeNode(asStringMap(item), null, ctx);
                    }
                }
            }

            for (String combinator : COMBINATORS) {
                Object branchObj = node.get(combinator);
                if (branchObj instanceof List<?> branches) {
                    Type branchType = branches.size() == 1 ? javaType : null;
                    for (Object branch : branches) {
                        if (branch instanceof Map<?, ?>) {
                            normalizeNode(asStringMap(branch), branchType, ctx);
                        }
                    }
                }
            }
        } finally {
            if (enteredRecord) {
                ctx.activeTypes.remove(rawClass);
            }
        }
    }

    private static void makeNullable(Map<String, Object> schema) {
        if (schema.containsKey("$ref")) {
            Object ref = schema.remove("$ref");
            Map<String, Object> refBranch = new LinkedHashMap<>();
            refBranch.put("$ref", ref);
            Map<String, Object> nullBranch = new LinkedHashMap<>();
            nullBranch.put("type", "null");
            List<Object> anyOf = new ArrayList<>(2);
            anyOf.add(refBranch);
            anyOf.add(nullBranch);
            schema.put("anyOf", anyOf);
            return;
        }
        Object typeObj = schema.get("type");
        if (typeObj instanceof String typeStr) {
            if (!"null".equals(typeStr)) {
                List<Object> types = new ArrayList<>(2);
                types.add(typeStr);
                types.add("null");
                schema.put("type", types);
            }
            addNullToEnumIfPresent(schema);
            return;
        }
        if (typeObj instanceof List<?> typeList) {
            List<Object> mutableTypes = asObjectList(typeList);
            if (!mutableTypes.contains("null")) {
                mutableTypes.add("null");
            }
            addNullToEnumIfPresent(schema);
            return;
        }
        Object anyOfObj = schema.get("anyOf");
        if (anyOfObj instanceof List<?> anyOfList) {
            List<Object> mutableAnyOf = asObjectList(anyOfList);
            boolean hasNull = mutableAnyOf.stream()
                    .filter(Map.class::isInstance)
                    .map(StructuredOutputSchemaBuilder::asStringMap)
                    .anyMatch(branch -> "null".equals(branch.get("type")));
            if (!hasNull) {
                Map<String, Object> nullBranch = new LinkedHashMap<>();
                nullBranch.put("type", "null");
                mutableAnyOf.add(nullBranch);
            }
        }
    }

    private static void addNullToEnumIfPresent(Map<String, Object> schema) {
        if (schema.get("enum") instanceof List<?> enumList) {
            List<Object> mutable = asObjectList(enumList);
            if (!mutable.contains(null)) {
                mutable.add(null);
            }
        }
    }

    private static Map<String, Object> orderPropertiesByDeclaration(Map<String, Object> props, Class<?> rawClass) {
        if (rawClass == null || !rawClass.isRecord()) {
            return props;
        }
        Map<String, Object> ordered = new LinkedHashMap<>(props.size());
        for (RecordComponent component : rawClass.getRecordComponents()) {
            String jsonName = jsonPropertyName(rawClass, component);
            String key = (jsonName != null && !jsonName.isEmpty() && props.containsKey(jsonName))
                    ? jsonName : component.getName();
            if (props.containsKey(key) && !ordered.containsKey(key)) {
                ordered.put(key, props.get(key));
            }
        }
        for (Map.Entry<String, Object> entry : props.entrySet()) {
            ordered.putIfAbsent(entry.getKey(), entry.getValue());
        }
        return ordered;
    }

    private static Map<String, RecordComponentInfo> recordComponents(Class<?> rawClass) {
        if (rawClass == null || !rawClass.isRecord()) {
            return Map.of();
        }
        RecordComponent[] components = rawClass.getRecordComponents();
        Map<String, RecordComponentInfo> result = new HashMap<>(components.length * 2);
        for (RecordComponent component : components) {
            boolean nullable = isNullable(rawClass, component);
            RecordComponentInfo info = new RecordComponentInfo(component.getGenericType(), nullable);
            result.put(component.getName(), info);
            String jsonName = jsonPropertyName(rawClass, component);
            if (jsonName != null && !jsonName.isEmpty()) {
                result.put(jsonName, info);
            }
        }
        return result;
    }

    private static boolean isNullable(Class<?> recordClass, RecordComponent component) {
        if (hasNullableAnnotation(component.getAnnotations())
                || hasNullableAnnotation(component.getAccessor().getAnnotations())) {
            return true;
        }
        // org.springframework.lang.Nullable lacks @Target(RECORD_COMPONENT); javac copies it to the backing field.
        Field backing = declaredField(recordClass, component.getName());
        return backing != null && hasNullableAnnotation(backing.getAnnotations());
    }

    private static boolean hasNullableAnnotation(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            Class<? extends Annotation> annType = annotation.annotationType();
            String fqn = annType.getName();
            if ("org.springframework.lang.Nullable".equals(fqn)
                    || "jakarta.annotation.Nullable".equals(fqn)
                    || "Nullable".equals(annType.getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    private static String jsonPropertyName(Class<?> recordClass, RecordComponent component) {
        JsonProperty ann = component.getAnnotation(JsonProperty.class);
        if (ann == null) {
            ann = component.getAccessor().getAnnotation(JsonProperty.class);
        }
        if (ann == null) {
            Field backing = declaredField(recordClass, component.getName());
            if (backing != null) {
                ann = backing.getAnnotation(JsonProperty.class);
            }
        }
        return ann == null ? null : ann.value();
    }

    private static Field declaredField(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException missing) {
            return null;
        }
    }

    private static boolean isEmptySchema(Map<String, Object> node) {
        return !node.containsKey("type")
                && !node.containsKey("properties")
                && !node.containsKey("$ref")
                && !node.containsKey("anyOf")
                && !node.containsKey("enum")
                && !node.containsKey("const");
    }

    private static boolean isType(Object typeObj, String expected) {
        if (expected.equals(typeObj)) {
            return true;
        }
        return typeObj instanceof List<?> list && list.contains(expected);
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> cls) {
            return cls;
        }
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> cls) {
            return cls;
        }
        return null;
    }

    private static Type collectionElementType(Type type) {
        if (type instanceof Class<?> cls && cls.isArray()) {
            return cls.getComponentType();
        }
        if (type instanceof ParameterizedType pt) {
            Class<?> raw = rawClass(pt.getRawType());
            if (raw != null && Collection.class.isAssignableFrom(raw) && pt.getActualTypeArguments().length == 1) {
                return pt.getActualTypeArguments()[0];
            }
        }
        return null;
    }

    private static Type mapValueType(Type type) {
        if (type instanceof ParameterizedType pt) {
            Class<?> raw = rawClass(pt.getRawType());
            if (raw != null && Map.class.isAssignableFrom(raw) && pt.getActualTypeArguments().length == 2) {
                return pt.getActualTypeArguments()[1];
            }
        }
        return null;
    }

    static String toSchemaName(Class<?> type) {
        String simple = type.getSimpleName();
        if (simple == null || simple.isBlank()) {
            return DEFAULT_SCHEMA_NAME;
        }
        String snake = simple
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^a-zA-Z0-9_-]", "_")
                .replaceAll("_+", "_")
                .toLowerCase(Locale.ROOT);
        while (snake.startsWith("_")) {
            snake = snake.substring(1);
        }
        while (snake.endsWith("_")) {
            snake = snake.substring(0, snake.length() - 1);
        }
        if (snake.isEmpty()) {
            return DEFAULT_SCHEMA_NAME;
        }
        return snake.length() > MAX_SCHEMA_NAME_LENGTH ? snake.substring(0, MAX_SCHEMA_NAME_LENGTH) : snake;
    }

    private static Map<String, Object> deepCopyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>(source.size());
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), deepCopyValue(entry.getValue()));
        }
        return copy;
    }

    private static Object deepCopyValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return deepCopyMap(map);
        }
        if (value instanceof Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(deepCopyValue(item));
            }
            return copy;
        }
        return value;
    }

    private static Map<String, Object> freezeMap(Map<String, Object> source) {
        Map<String, Object> frozen = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            frozen.put(entry.getKey(), freezeValue(entry.getValue()));
        }
        return Collections.unmodifiableMap(frozen);
    }

    private static Object freezeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return freezeMap(asStringMap(map));
        }
        if (value instanceof List<?> list) {
            List<Object> frozen = new ArrayList<>(list.size());
            for (Object item : list) {
                frozen.add(freezeValue(item));
            }
            return Collections.unmodifiableList(frozen);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asObjectList(Object value) {
        return (List<Object>) value;
    }

    private record RecordComponentInfo(Type genericType, boolean nullable) {
    }

    private static final class NormalizeContext {

        private boolean strict = true;
        private final Set<Class<?>> activeTypes = new HashSet<>();
        private final Map<String, Map<String, Object>> defs = new LinkedHashMap<>();
        private final Map<String, Type> defTypes = new HashMap<>();
        private final Set<String> normalizedDefs = new HashSet<>();
        private final Deque<String> typedQueue = new ArrayDeque<>();

        void registerDefContainer(String prefix, Object container) {
            if (!(container instanceof Map<?, ?> map)) {
                return;
            }
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> defSchema) {
                    defs.put(prefix + entry.getKey(), asStringMap(defSchema));
                }
            }
        }

        void bindDefType(String ref, Type type) {
            if (!defs.containsKey(ref) || normalizedDefs.contains(ref)) {
                return;
            }
            if (defTypes.putIfAbsent(ref, type) == null) {
                typedQueue.add(ref);
            }
        }

        void drainDefs(StructuredOutputSchemaBuilder owner) {
            drainTyped(owner);
            for (Map.Entry<String, Map<String, Object>> entry : defs.entrySet()) {
                if (normalizedDefs.add(entry.getKey())) {
                    owner.normalizeNode(entry.getValue(), defTypes.get(entry.getKey()), this);
                    drainTyped(owner);
                }
            }
        }

        private void drainTyped(StructuredOutputSchemaBuilder owner) {
            while (!typedQueue.isEmpty()) {
                String ref = typedQueue.poll();
                if (normalizedDefs.add(ref)) {
                    owner.normalizeNode(defs.get(ref), defTypes.get(ref), this);
                }
            }
        }
    }
}
