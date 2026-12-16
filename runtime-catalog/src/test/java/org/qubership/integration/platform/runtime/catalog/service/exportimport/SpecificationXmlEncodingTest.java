package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.chain.model.ImportSystemModel;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader;
import org.qubership.integration.platform.io.readers.system.ServiceFileUtil;
import org.qubership.integration.platform.parsers.configuration.SaxParserFactoryConfiguration;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlRootFileParser;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SpecificationGroupRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.ConfigParameterService;
import org.qubership.integration.platform.runtime.catalog.service.SpecificationGroupService;
import org.qubership.integration.platform.runtime.catalog.service.SystemBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ExportableObjectWriterVisitor;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationParserService;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.data.util.Pair;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.parsers.SAXParserFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpecificationXmlEncodingTest {
    private static final String REQUEST_SCHEMA = """
            <?xml version="1.0" encoding="ISO-8859-1"?>
            <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema">
              <xsd:simpleType name="Locality">
                <xsd:restriction base="xsd:string">
                  <xsd:enumeration value="Québec"/>
                </xsd:restriction>
              </xsd:simpleType>
            </xsd:schema>
            """;

    @ParameterizedTest
    @CsvSource({"false, ISO-8859-1", "true, ISO-8859-1", "false, UTF-8", "true, UTF-8"})
    void projectArchiveKeepsWsdlAndXsdBytes(boolean legacy, String wsdlEncoding, @TempDir Path project) throws Exception {
        Path sample = Path.of(getClass().getResource("/conformance/wsdl-hello-service/source.input.wsdl").toURI());
        byte[] wsdl = Files.readString(sample)
                .replace("UTF-8\"?>", wsdlEncoding + "\"?>\n<!-- Crème -->")
                .replace("<xsd:schema targetNamespace=\"http://example.com/hello\">",
                        "<xsd:schema xmlns:tns=\"http://example.com/hello\" targetNamespace=\"http://example.com/hello\">"
                                + "<xsd:include schemaLocation=\"request.xsd\"/>")
                .replace("name=\"lastName\" type=\"xsd:string\"", "name=\"lastName\" type=\"tns:Locality\"")
                .getBytes(Charset.forName(wsdlEncoding));
        byte[] xsd = REQUEST_SCHEMA.getBytes(StandardCharsets.ISO_8859_1);
        Path service = writeProject(project, wsdl, xsd);
        YAMLMapper mapper = new YAMLMapper();
        VersionsGetterService versions = new VersionsGetterService(List.of());
        IntegrationSystemReader reader = new IntegrationSystemReader(mapper, new FileMigrationService(mapper, versions, List.of()), versions, List.of());
        ExportableObjectWriterVisitor writer = new ExportableObjectWriterVisitor(mapper);

        ImportSystemModel model = reader.read(service.toFile()).getSpecificationGroups().getFirst().getSystemModels().getFirst();
        SAXParserFactory saxParser = new SaxParserFactoryConfiguration().wsdlVersionSaxParserFactory();
        WsdlSpecificationParser parser = new WsdlSpecificationParser(new WsdlVersionParser(saxParser));
        List<org.qubership.integration.platform.parsers.SpecificationSource> sources = model.getSpecificationSources().stream()
                .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                        source.getName(), source.getSource(), source.isMainSource()))
                .toList();
        List<ParsedOperation> operations = parser.parseStoredSpecification(sources).getOperations();
        assertThat(operations).extracting(ParsedOperation::getName).containsExactly("sayHello");
        assertThat(operations.getFirst().getRequestSchema().toString()).contains("Québec");

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(archive)) {
            for (ImportSpecificationSource source : model.getSpecificationSources()) {
                String entryName = ServiceFileUtil.sourceEntryName(source.getFileName(), legacy);
                writer.visit(new ExportedSpecificationSource(source.getId(), source.getSource(), entryName), zip, "services/soap/");
            }
        }

        Map<String, byte[]> exported = readEntries(archive.toByteArray());
        String path = legacy ? "services/soap/source-v1/" : "services/soap/resources/source-v1/";
        assertAll(
                () -> assertArrayEquals(wsdl, exported.get(path + "hello.wsdl"), "hello.wsdl"),
                () -> assertArrayEquals(xsd, exported.get(path + "request.xsd"), "request.xsd"));
    }

    @Test
    void multipartImportFindsTheUtf16RootAndKeepsBothSourceFiles() throws Exception {
        byte[] wsdl = """
                <?xml version="1.0" encoding="UTF-16"?>
                <definitions xmlns="http://schemas.xmlsoap.org/wsdl/" targetNamespace="urn:hello" xmlns:tns="urn:hello">
                  <portType name="Port"/>
                  <binding name="Bonjour" type="tns:Port"/>
                  <service name="Café"/>
                </definitions>
                """.getBytes(StandardCharsets.UTF_16);
        byte[] xsd = REQUEST_SCHEMA.getBytes(StandardCharsets.ISO_8859_1);
        MultipartFile[] files = {
            new MockMultipartFile("files", "request.xsd", "application/xml", xsd),
            new MockMultipartFile("files", "hello.wsdl", "application/xml", wsdl)
        };
        IntegrationSystem system = IntegrationSystem.builder().protocol(OperationProtocol.SOAP).build();
        SpecificationGroup group = SpecificationGroup.builder().id("hello").system(system).build();
        SpecificationGroupRepository groups = mock(SpecificationGroupRepository.class);
        when(groups.getReferenceById("hello")).thenReturn(group);
        OperationParserService parser = mock(OperationParserService.class);
        when(parser.parse(eq("soap"), eq("hello"), any(), eq(OperationProtocol.SOAP), any(), any()))
                .thenReturn(new CompletableFuture<>());
        YAMLMapper yamlMapper = new YAMLMapper();
        SAXParserFactory saxParserFactory = new SaxParserFactoryConfiguration().wsdlVersionSaxParserFactory();
        SpecificationImportService service = new SpecificationImportService(parser, groups, mock(ConfigParameterService.class),
                new ProtocolExtractionService(yamlMapper, yamlMapper), yamlMapper, mock(SystemBaseService.class),
                mock(SystemModelBaseService.class), mock(SpecificationGroupService.class), new TransactionHandler(),
                new WsdlRootFileParser(saxParserFactory));

        service.importSpecification("hello", files);

        ArgumentCaptor<Collection<SpecificationSource>> sources = ArgumentCaptor.captor();
        verify(parser).parse(eq("soap"), eq("hello"), sources.capture(), eq(OperationProtocol.SOAP), any(), any());
        List<SpecificationSource> imported = List.copyOf(sources.getValue());
        assertAll(
                () -> assertEquals(List.of("hello.wsdl"), imported.stream().filter(SpecificationSource::isMainSource)
                        .map(SpecificationSource::getName).toList()),
                () -> assertArrayEquals(wsdl, XmlSourceEncoding.toBytes(imported.get(1).getSource()), "hello.wsdl"),
                () -> assertArrayEquals(xsd, XmlSourceEncoding.toBytes(imported.get(0).getSource()), "request.xsd"),
                () -> assertEquals(DigestUtils.sha256Hex(wsdl), imported.get(1).getSourceHash()));
    }

    @Test
    void singleSpecificationDownloadReturnsTheOriginalXml() throws IOException {
        byte[] xml = REQUEST_SCHEMA.getBytes(StandardCharsets.ISO_8859_1);
        SpecificationGroup group = SpecificationGroup.builder().id("payment").name("Payment").build();
        SystemModel model = SystemModel.builder().id("payment-1").name("One").specificationGroup(group).build();
        model.addProvidedSpecificationSource(SpecificationSource.builder()
                .id("details").name("details.xsd").source(XmlSourceEncoding.fromBytes(xml)).build());
        SystemModelService models = mock(SystemModelService.class);
        when(models.getSystemModelOrElseNull(model.getId())).thenReturn(model);
        SpecificationExportService export = new SpecificationExportService(models, mock(SpecificationGroupService.class), mock(ActionsLogService.class));

        Pair<byte[], String> downloaded = export.exportSpecifications(List.of(model.getId()), null);

        assertEquals("details.xsd", downloaded.getSecond());
        assertArrayEquals(xml, downloaded.getFirst());
    }

    private static Path writeProject(Path project, byte[] wsdl, byte[] xsd) throws IOException {
        Path service = Files.writeString(project.resolve("soap.service.cip.yaml"), """
                id: soap
                name: SOAP Service
                content:
                  integrationSystemType: EXTERNAL
                  protocol: SOAP
                """);
        Files.writeString(project.resolve("hello.api-group.cip.yaml"), """
                id: hello
                name: Hello
                content:
                  parentId: soap
                  apis: [v1]
                """);
        Files.writeString(project.resolve("v1.api.cip.yaml"), """
                id: v1
                name: v1
                content:
                  version: v1
                  specificationType: wsdl
                  specifications:
                    - filePath: source-v1/hello.wsdl
                      isRoot: true
                    - filePath: source-v1/request.xsd
                """);
        Path resources = Files.createDirectories(project.resolve("resources/source-v1"));
        Files.write(resources.resolve("hello.wsdl"), wsdl);
        Files.write(resources.resolve("request.xsd"), xsd);
        return service;
    }

    private static Map<String, byte[]> readEntries(byte[] archive) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }
}
