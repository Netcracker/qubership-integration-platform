package org.qubership.integration.platform.runtime.catalog.service.exportimport.migrations;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.commons.support.ReflectionSupport;
import org.qubership.integration.platform.io.readers.migrations.ImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.chain.ChainImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.mcp.MCPServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.runtime.catalog.CatalogApplicationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Modifier;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ImportMigrationRegistrationTest extends CatalogApplicationTest {

    @Autowired
    private ApplicationContext context;

    @ParameterizedTest
    @ValueSource(classes = {ChainImportFileMigration.class, ServiceImportFileMigration.class,
            MCPServiceImportFileMigration.class})
    void registersEveryMigrationOnce(Class<? extends ImportFileMigration> family) {
        List<Class<?>> implementations = ReflectionSupport.findAllClassesInPackage(
                family.getPackageName(),
                type -> family.isAssignableFrom(type) && !Modifier.isAbstract(type.getModifiers()),
                name -> true);
        var registered = context.getBeansOfType(family).values();

        assertThat(implementations).isNotEmpty();
        assertThat(registered).extracting(Object::getClass).containsExactlyInAnyOrderElementsOf(implementations);
        assertThat(registered).extracting(ImportFileMigration::getVersion).doesNotHaveDuplicates();
    }
}
