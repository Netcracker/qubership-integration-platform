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

package org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations;

import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface OperationRepository extends JpaRepository<Operation, String>, OperationFilterRepository {
    @Query(value = """
            select count(*) from (
                select pg_advisory_xact_lock(hashtextextended(operation_id, 1))
                from unnest(cast(:ids as text[])) as input(operation_id)
                order by operation_id
            ) as locked
            """, nativeQuery = true)
    long lockImportIds(String[] ids);

    @Query("select operation.id from Operation operation where operation.id in :ids")
    Set<String> findExistingIds(Collection<String> ids);

    @Query("""
            select operation.id as id, operation.systemModel.id as modelId
            from Operation operation
            where operation.id in :ids and operation.systemModel is not null
            """)
    List<OperationOwner> findOwnersByIds(Collection<String> ids);

    @Query("""
            select operation.id as id, operation.systemModel.id as modelId
            from Operation operation
            where operation.systemModel.id in :modelIds
            """)
    List<OperationOwner> findOwnersByModelIds(Collection<String> modelIds);

    interface OperationOwner {
        String getId();

        String getModelId();
    }
}
