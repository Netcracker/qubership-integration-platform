package org.qubership.integration.platform.runtime.catalog.cr.k8s;

import com.google.gson.annotations.SerializedName;
import io.kubernetes.client.common.KubernetesObject;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import lombok.*;

import java.util.List;

@Builder
public class ConsulKV implements KubernetesObject {
    public static final String API_GROUP = "netcracker.com";
    public static final String API_VERSION = "v1";
    public static final String KIND = "ConsulKV";
    public static final String LIST_KIND = "ConsulKVs";

    public static final String SERIALIZED_NAME_API_VERSION = "apiVersion";
    @Setter
    @SerializedName(SERIALIZED_NAME_API_VERSION)
    private String apiVersion;

    public static final String SERIALIZED_NAME_KIND = "kind";
    @Setter
    @SerializedName(SERIALIZED_NAME_KIND)
    private String kind;

    public static final String SERIALIZED_NAME_METADATA = "metadata";
    @Setter
    @SerializedName(SERIALIZED_NAME_METADATA)
    private V1ObjectMeta metadata;

    public ConsulKV() {
    }

    public ConsulKV(String apiVersion, String kind, V1ObjectMeta metadata, ConsulKVSpec spec) {
        this.apiVersion = apiVersion;
        this.kind = kind;
        this.metadata = metadata;
        this.spec = spec;
    }

    @Override
    public V1ObjectMeta getMetadata() {
        return metadata;
    }

    @Override
    public String getApiVersion() {
        return apiVersion;
    }

    @Override
    public String getKind() {
        return kind;
    }

    @Getter
    @Setter
    @SerializedName("spec")
    private ConsulKVSpec spec;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ConsulKVSpec {
        @SerializedName("kv")
        private List<ConsulKVItem> kv;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ConsulKVItem {
        @SerializedName("key")
        private String key;

        @SerializedName("value")
        private String value;
    }
}
