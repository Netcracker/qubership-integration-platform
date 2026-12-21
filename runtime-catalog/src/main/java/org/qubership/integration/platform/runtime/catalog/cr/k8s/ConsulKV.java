package org.qubership.integration.platform.runtime.catalog.cr.k8s;

import com.google.gson.annotations.SerializedName;
import io.kubernetes.client.common.KubernetesObject;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Builder
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ConsulKV implements KubernetesObject {
    public static final String API_GROUP = "netcracker.com";
    public static final String API_VERSION = "v1";
    public static final String RESOURCE_KIND = "ConsulKV";
    public static final String LIST_KIND = "ConsulKVs";

    @SerializedName("apiVersion")
    private String apiVersion;

    @SerializedName("kind")
    private String kind;

    @SerializedName("metadata")
    private V1ObjectMeta metadata;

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
