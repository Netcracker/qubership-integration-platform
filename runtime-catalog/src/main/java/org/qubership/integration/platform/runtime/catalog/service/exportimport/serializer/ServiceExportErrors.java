package org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer;

import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;

final class ServiceExportErrors {
    private ServiceExportErrors() {
    }

    static ServiceFormatException formatFailure(SystemModel model, String reason, String action) {
        return formatFailure(model, reason, action, null);
    }

    static ServiceFormatException formatFailure(SystemModel model, String reason, String action, Throwable cause) {
        SpecificationGroup group = model.getSpecificationGroup();
        return new ServiceFormatException(group.getSystem().getId(), group.getId(), model.getId(), reason, action, cause);
    }
}
