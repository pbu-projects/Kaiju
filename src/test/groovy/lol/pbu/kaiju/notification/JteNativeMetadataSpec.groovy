package lol.pbu.kaiju.notification

import gg.jte.ContentType
import gg.jte.TemplateEngine
import gg.jte.TemplateNotFoundException
import gg.jte.runtime.ClassInfo
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Stream

class JteNativeMetadataSpec extends Specification {

    private static final String REFLECT_CONFIG_PATH = "META-INF/native-image/lol.pbu/kaiju-jte/reflect-config.json"
    private static final String PRECOMPILED_PACKAGE = "gg.jte.generated.precompiled"
    private static final String JTE_NAME_FIELD = "JTE_NAME"
    private static final String JTE_LINE_INFO_FIELD = "JTE_LINE_INFO"
    private static final Path VIEWS_DIR = Path.of("src/main/resources/views")

    private static List<String> discoverTemplatePaths() {
        try (Stream<Path> stream = Files.walk(VIEWS_DIR)) {
            return stream
                    .filter { Path path -> Files.isRegularFile(path) && path.toString().endsWith(".jte") }
                    .map { Path path -> VIEWS_DIR.relativize(path).toString().replace('\\', '/') }
                    .sorted()
                    .toList()
        }
    }

    private static List<Map<String, Object>> loadReflectConfig() {
        ClassLoader loader = JteNativeMetadataSpec.classLoader
        try (InputStream stream = loader.getResourceAsStream(REFLECT_CONFIG_PATH)) {
            assert stream != null: "Missing classpath resource: ${REFLECT_CONFIG_PATH}"
            return JsonMapper.createDefault().readValue(
                    stream,
                    Argument.listOf(Argument.mapOf(String, Object))
            )
        }
    }

    def "generated reflect config includes every view template with required JTE fields"() {
        given: "all view templates under src/main/resources/views"
        List<String> templatePaths = discoverTemplatePaths()
        Set<String> expectedClassNames = templatePaths
                .collect { String path -> new ClassInfo(path, PRECOMPILED_PACKAGE).fullName }
                .toSet()

        when: "loading the generated GraalVM reflect config from the classpath"
        List<Map<String, Object>> entries = loadReflectConfig()
        List<String> registeredNames = entries.collect { it.name as String }
        Set<String> registeredSet = registeredNames.toSet()
        List<String> invalidEntries = entries.collectMany { Map<String, Object> entry ->
            String name = entry.name as String
            List<String> reasons = []
            try {
                Class.forName(name, false, JteNativeMetadataSpec.classLoader)
            } catch (ClassNotFoundException ignored) {
                reasons.add("class not on classpath")
            }
            if (entry.allDeclaredMethods != true) {
                reasons.add("allDeclaredMethods=${entry.allDeclaredMethods}")
            }
            List<String> fieldNames = (entry.fields as List<Map<String, Object>> ?: []).collect { it.name as String }
            if (fieldNames != [JTE_NAME_FIELD, JTE_LINE_INFO_FIELD]) {
                reasons.add("fields=${fieldNames}")
            }
            reasons.isEmpty() ? [] : ["${name}: ${reasons.join(', ')}".toString()]
        }

        then: "every template has a unique valid entry with allDeclaredMethods and required fields"
        verifyAll {
            !entries.isEmpty()
            registeredSet.size() == entries.size()
            registeredSet == expectedClassNames
            invalidEntries.isEmpty()
        }
    }

    @Unroll
    def "precompiled engine loads '#templatePath' and exposes JTE metadata fields"() {
        given: "a precompiled HTML template engine and the generated template class"
        TemplateEngine engine = TemplateEngine.createPrecompiled(ContentType.Html)
        String className = new ClassInfo(templatePath, PRECOMPILED_PACKAGE).fullName

        when: "preparing the template for rendering and reading its metadata fields"
        engine.prepareForRendering(templatePath)
        Class<?> templateClass = Class.forName(className, false, JteNativeMetadataSpec.classLoader)
        Object jteName = templateClass.getField(JTE_NAME_FIELD).get(null)
        Object lineInfo = templateClass.getField(JTE_LINE_INFO_FIELD).get(null)

        then: "the template loads cleanly and exposes matching JTE metadata"
        verifyAll {
            engine.hasTemplate(templatePath)
            jteName == templatePath
            lineInfo instanceof int[]
            (lineInfo as int[]).length > 0
        }

        where:
        templatePath << discoverTemplatePaths()
    }

    def "precompiled engine rejects a missing template name"() {
        given: "a precompiled HTML template engine"
        TemplateEngine engine = TemplateEngine.createPrecompiled(ContentType.Html)

        when: "asking for a template that does not exist"
        engine.prepareForRendering("emails/does-not-exist.jte")

        then: "it throws TemplateNotFoundException"
        thrown(TemplateNotFoundException)
    }
}
