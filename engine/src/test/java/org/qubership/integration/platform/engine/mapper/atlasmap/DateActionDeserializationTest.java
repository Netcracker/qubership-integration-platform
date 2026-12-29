package org.qubership.integration.platform.engine.mapper.atlasmap;

import io.atlasmap.json.v2.JsonDataSource;
import io.atlasmap.json.v2.JsonField;
import io.atlasmap.v2.AtlasMapping;
import io.atlasmap.v2.DataSource;
import io.atlasmap.v2.DataSourceType;
import io.atlasmap.v2.FieldType;
import io.atlasmap.v2.Mapping;
import io.atlasmap.v2.Mappings;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.processors.MapperProcessor;
import org.qubership.integration.platform.engine.configuration.MapperConfiguration;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.util.AtlasMapUtils;
import org.qubership.integration.platform.mapper.GeneratedField;

import java.util.ArrayList;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DateActionDeserializationTest {
    @Test
    void mapsDateUsingCustomFormatAction() throws Exception {
        AtlasMapping atlasMapping = new AtlasMapping();
        atlasMapping.setName("dateMapping");
        atlasMapping.setProperties(new io.atlasmap.v2.Properties());

        JsonDataSource source = new JsonDataSource();
        source.setId("source");
        source.setName("source");
        source.setUri("atlas:cip:json:source");
        source.setDataSourceType(DataSourceType.SOURCE);
        JsonDataSource target = new JsonDataSource();
        target.setId("target");
        target.setName("target");
        target.setUri("atlas:cip:json:target");
        target.setDataSourceType(DataSourceType.TARGET);
        atlasMapping.getDataSource().add(source);
        atlasMapping.getDataSource().add(target);

        JsonField input = new JsonField();
        input.setDocId("source");
        input.setPath("/sourceDate");
        input.setName("sourceDate");
        input.setFieldType(FieldType.STRING);
        JsonField output = new JsonField();
        output.setDocId("target");
        output.setPath("/targetDate");
        output.setName("targetDate");
        output.setFieldType(FieldType.STRING);
        AtlasMapUtils.CIPFormatDateTime action = new AtlasMapUtils.CIPFormatDateTime();
        action.setReturnUnixTimeInput(false);
        action.setReturnUnixTimeOutput(false);
        action.setInputFormat("yyyy-MM-dd");
        action.setInputLocale("en_US");
        action.setInputTimezone("UTC");
        action.setOutputFormat("dd/MM/yyyy");
        action.setOutputLocale("en_US");
        action.setOutputTimezone("UTC");
        output.setActions(new ArrayList<>(java.util.List.of(action)));
        Mapping mapping = new Mapping();
        mapping.setId("dateMapping");
        mapping.getInputField().add(input);
        mapping.getOutputField().add(output);
        Mappings mappings = new Mappings();
        mappings.getMapping().add(mapping);
        atlasMapping.setMappings(mappings);

        MapperConfiguration mapperConfiguration = new MapperConfiguration();
        String mappingJson = mapperConfiguration.objectMapper().writeValueAsString(atlasMapping);
        DefaultExchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.setProperty(Properties.MAPPING_CONFIG, mappingJson);
        exchange.getMessage().setBody("{\"sourceDate\":\"2026-12-25\"}");

        new MapperProcessor(mapperConfiguration.objectMapper()).process(exchange);

        assertTrue(exchange.getMessage().getBody(String.class).contains("25/12/2026"));
    }

    @Test
    void mapsGeneratedCurrentDateUsingCustomFormatAction() throws Exception {
        AtlasMapping atlasMapping = new AtlasMapping();
        atlasMapping.setName("generatedDateMapping");
        atlasMapping.setProperties(new io.atlasmap.v2.Properties());

        DataSource source = new DataSource();
        source.setId("currentDate");
        source.setName("currentDate");
        source.setUri("atlas:cip:generated:currentDate?name=currentDate&parameter=false&parameter=dd%2FMM%2Fyyyy&parameter=&parameter=");
        source.setDataSourceType(DataSourceType.SOURCE);
        JsonDataSource target = new JsonDataSource();
        target.setId("target");
        target.setName("target");
        target.setUri("atlas:cip:json:target");
        target.setDataSourceType(DataSourceType.TARGET);
        atlasMapping.getDataSource().add(source);
        atlasMapping.getDataSource().add(target);

        GeneratedField input = new GeneratedField();
        input.setDocId("currentDate");
        input.setPath("/currDate");
        input.setFieldType(FieldType.STRING);
        AtlasMapUtils.CIPFormatDateTime action = new AtlasMapUtils.CIPFormatDateTime();
        action.setReturnUnixTimeInput(false);
        action.setReturnUnixTimeOutput(false);
        action.setInputFormat("dd/MM/yyyy");
        action.setInputLocale("");
        action.setInputTimezone("");
        action.setOutputFormat("MM/dd/yyyy");
        action.setOutputLocale("");
        action.setOutputTimezone("");
        input.setActions(new ArrayList<>(java.util.List.of(action)));
        JsonField output = new JsonField();
        output.setDocId("target");
        output.setPath("/currDate");
        output.setName("currDate");
        output.setFieldType(FieldType.STRING);
        Mapping mapping = new Mapping();
        mapping.setId("generatedDateMapping");
        mapping.getInputField().add(input);
        mapping.getOutputField().add(output);
        Mappings mappings = new Mappings();
        mappings.getMapping().add(mapping);
        atlasMapping.setMappings(mappings);

        MapperConfiguration mapperConfiguration = new MapperConfiguration();
        String mappingJson = mapperConfiguration.objectMapper().writeValueAsString(atlasMapping);
        DefaultExchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.setProperty(Properties.MAPPING_CONFIG, mappingJson);
        exchange.getMessage().setBody("{}");

        Locale originalLocale = Locale.getDefault();
        TimeZone originalTimeZone = TimeZone.getDefault();
        try {
            Locale.setDefault(Locale.US);
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            new MapperProcessor(mapperConfiguration.objectMapper()).process(exchange);
        } finally {
            Locale.setDefault(originalLocale);
            TimeZone.setDefault(originalTimeZone);
        }

        assertTrue(exchange.getMessage().getBody(String.class).matches(".*\\d{2}/\\d{2}/\\d{4}.*"));
    }
}
