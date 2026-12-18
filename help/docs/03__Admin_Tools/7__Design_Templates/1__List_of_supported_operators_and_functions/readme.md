# List of supported operators and functions

## Description

---

### Overview

**Generate DDS** uses a FreeMarker template (`.ftl`) to turn chain data into a Markdown document.
To see a complete example, export the **Default** template from [Design Templates](../readme.md).

Use `${...}` to insert a value. The `!` operator supplies a fallback for a missing value. An empty string stays empty.
The **Default** template defines `EMPTY_PLACEHOLDER` as `"N/A"`. If you use it in a custom template, define it before the first use.

Use `<#list>...</#list>` to iterate over a collection and `<#if>...</#if>` to test a condition.
In this example, `trigger` refers to the current HTTP trigger. The `<#else>` block runs when the list is empty.

```ftl
<#assign EMPTY_PLACEHOLDER = "N/A">
# ${chain.name}

<#list chain.elements.httpTriggers as trigger>
- ${trigger.name} (${trigger.properties.endpointAllowedMethods} ${trigger.properties.endpointUri})
  ${trigger.description!EMPTY_PLACEHOLDER}
<#else>
No HTTP triggers.
</#list>
```

The table uses the loop variable names from **Default**. Use expressions such as `${trigger.name}` inside the corresponding loop.
For request and response schemas, assign `schema` inside the content type loop before you use `schema.properties` or `schema.definitions`.

| Corresponds To | Function | Description | Sample |
|:---------------|:---------|:------------|:-------|
| Template | `<#assign EMPTY_PLACEHOLDER = "N/A">` | Defines the fallback text for this template. | `${EMPTY_PLACEHOLDER}` prints `N/A`. |
| Template | `<#include "default">` | Includes another design template by its ID. The ID is the template name in lowercase. | For **OrderHeader**, use `<#include "orderheader">`. |
| Chain → **General Info** → **Name** | `${chain.name}` | Chain name. | Order processing |
| Chain → **General Info** → **Description** | `${chain.description!EMPTY_PLACEHOLDER}` | Short description of the chain. | Validate incoming orders. |
| Chain → **Extended Description** → **Business Description** | `${chain.doc.businessDescription!EMPTY_PLACEHOLDER}` | Business purpose of the chain. | Check stock before accepting an order. |
| Chain → **Extended Description** → **Assumptions** | `${chain.doc.assumptions!EMPTY_PLACEHOLDER}` | Assumptions about the integration. | Each order has a customer ID. |
| Chain → **Extended Description** → **Out of Scope** | `${chain.doc.outOfScope!EMPTY_PLACEHOLDER}` | Work outside the scope of the chain. | Payment processing |
| Chain → Sequence diagram | `${chain.doc.simpleSeqDiagram.mermaid}` | Mermaid source for the simple sequence diagram. | `sequenceDiagram` |
| Chain → Sequence diagram | `${chain.doc.simpleSeqDiagram.plantuml}` | PlantUML source for the simple sequence diagram. | `@startuml` |
| Chain → Sequence diagram | `![simpleSeqMermaidDiagram](./img/simple-sequence-diagram-mermaid.svg)` | Use this Markdown image path to display the diagram in **Document Preview** and in the downloaded document. | `img/simple-sequence-diagram-mermaid.svg` |
| Chain element | `${element.id}` | Element ID. Use the variable from the enclosing loop in place of `element`. | `${mapper.id}` |
| Chain element | `${element.name}` | Element name. | Check stock |
| Chain element | `${element.description!EMPTY_PLACEHOLDER}` | Element description. | Check the available quantity. |
| Chain element | `${element.type}` | Element type identifier. | `service-call` |
| Chain element | `${element.typeName}` | Display name of the element type. | `${trigger.typeName}` prints `HTTP Trigger`. `${sc.typeName}` prints `Service Call`. |
| HTTP Trigger → **Endpoint** | `<#list chain.elements.httpTriggersImplemented as trigger>` | Lists HTTP triggers that use an implemented service. | `${trigger.name}` |
| HTTP Trigger | `<#list chain.elements.httpTriggers as trigger>` | Lists all HTTP triggers, including those with custom endpoints. | `${trigger.name}` |
| HTTP Trigger → **Name** | `${trigger.name}` | Trigger name. | Create order |
| HTTP Trigger → **Description** | `${trigger.description!EMPTY_PLACEHOLDER}` | Trigger description. | Accept an order. |
| HTTP Trigger → **Endpoint** | `${trigger.properties.endpointUri}` | Route prefix followed by the configured URI or, if the URI is empty, the operation path. | `/routes/orders` |
| HTTP Trigger → **Endpoint** | `${trigger.properties.endpointAllowedMethods}` | HTTP methods allowed by the trigger. The value is `ALL` if no method restriction is set. | `POST` |
| HTTP Trigger → **Validate Request** → **Allowed Content Types** | `${trigger.properties.validateRequestContentType}` | Comma-separated content types, or `ALL` if the list is empty or missing. | `application/json, application/xml` |
| Service Call → **Endpoint** | `<#list chain.elements.httpServiceCalls as sc>` | Lists HTTP Service Calls with a service, specification, and operation selected. | `${sc.name}` |
| Service Call → **Name** | `${sc.name}` | Service Call name. | Check stock |
| Service Call → **Endpoint** | `${sc.properties.serviceName}` | Service name. | Inventory |
| Service Call → **Endpoint** | `${sc.properties.specificationName}` | API specification name. | Inventory API v1 |
| Service Call → **Endpoint** | `${sc.properties.operationName!EMPTY_PLACEHOLDER}` | Operation name. | getStock |
| Service Call → **Endpoint** | `${sc.properties.operationType}` | HTTP method of the selected operation. | `GET` |
| HTTP Trigger → Request schema | `<#list trigger.properties.requestSchema?keys as contentType>` | Lists request body content types, excluding the `parameters` entry. | `${contentType}` prints `application/json`. |
| HTTP Trigger → Response schema | `<#list trigger.properties.responseSchema?keys as responseCode>` | Lists response codes for the selected operation. | `${responseCode}` prints `201`. |
| HTTP Trigger → Response schema | `<#list trigger.properties.responseSchema[responseCode]?keys as contentType>` | Lists content types for the current response code. | `application/json` |
| Service Call → Request schema | `<#list sc.properties.requestSchema?keys as contentType>` | Lists request body content types, excluding the `parameters` entry. | `${contentType}` prints `application/json`. |
| Service Call → Response schema | `<#list sc.properties.responseSchema?keys as responseCode>` | Lists response codes for the selected operation. | `${responseCode}` prints `200`. |
| Service Call → Response schema | `<#list sc.properties.responseSchema[responseCode]?keys as contentType>` | Lists content types for the current response code. | `application/json` |
| Operation → Request schema | `<#assign schema = trigger.properties.requestSchema[contentType]>` | Selects the request schema inside the content type loop. For a Service Call, use `sc` in place of `trigger`. | `sc.properties.requestSchema[contentType]` |
| Operation → Response schema | `<#assign schema = sc.properties.responseSchema[responseCode][contentType]>` | Selects the response schema inside the response code and content type loops. For an HTTP trigger, use `trigger` in place of `sc`. | `trigger.properties.responseSchema[responseCode][contentType]` |
| Schema → Properties | `<#list schema.properties as property>` | Lists the properties of the selected request or response schema. | `${property.name}` |
| Schema → Definitions | `<#list schema.definitions?keys as definitionName>` | Lists named definitions from both `$defs` and `definitions`. | `${definitionName}` prints `OrderItem`. |
| Schema → Definitions | `<#list schema.definitions[definitionName] as property>` | Lists properties of the current definition. | `${property.name}` |
| Schema → Property | `${property.name}` | Property name, including the path for nested properties. | `customer.id` |
| Schema → Property | `${property.optionality}` | `mandatory` if the containing schema lists the property in `required`, otherwise `optional`. | `mandatory` |
| Schema → Property | `${property.type!EMPTY_PLACEHOLDER}` | Property type or reference. If the parser cannot determine the type, it returns `unknown type`. | `array of string` |
| Schema → Property | `${property.description!EMPTY_PLACEHOLDER}` | Description of the property. The catalog treats an empty property description as missing. | Customer identifier |
| Mapper | `<#list chain.elements.mappers as mapper>` | Lists Mapper elements (`mapper-2`) in the chain. | `${mapper.name}` |
| Mapper → **Name** | `${mapper.name}` | Mapper name. | Map order items |
| Mapper → Table view | `[//]:#(mapper-table-export-view-${mapper.id})` | Place this marker on its own line once per mapper. The web UI replaces it with the mapper's Markdown tables for preview and download. | Tables for constants, headers, properties, and body fields |
| Service Call → **Handle Response** | `<#list chain.elements.withErrorHandling as element>` | Lists Service Calls with at least one response handler, including handlers for successful responses. | `${element.name}` |
| Service Call → **Handle Response** | `<#list element.properties.errorHandling as errorHandling>` | Lists handlers with a response code for the current Service Call. | `${errorHandling.responseCode}` |
| Service Call → **Handle Response** | `${errorHandling.responseCode}` | Response label, which can be a specific code, a range label, or `Default`. | `2xx` |
| Service Call → **Handle Response** → **Action** | `${errorHandling.type!"None"}` | Handler action. **Scripting** appears as `Script`, **Mapper** as `Mapper`, and a missing action as `None`. | `Script` |
| Service Call → **Authorization** | `<#list chain.elements.withAuthorization as element>` | Lists all Service Calls, including those that inherit authorization. | `${element.name}` |
| Service Call → **Authorization** | `${element.properties.authorization.type!"Inherit"}` | Authorization type. The fallback is `Inherit` if the type is missing. | `Basic`, `Bearer`, `M2m`, `None`, or `Inherit` |
| HTTP Trigger → **Access Control Type** | `${trigger.properties.accessControl.type}` | Access control mode. | `NONE`, `RBAC`, or `ABAC` |
| HTTP Trigger → **Roles** | `<#if trigger.properties.accessControl.type == "ABAC">-<#else>${trigger.properties.accessControl.roles}</#if>` | **Default** prints `-` for ABAC. Otherwise it prints the roles or `Any role` if the list is empty. | `Any role` |
| HTTP Trigger → **Resource** | `${trigger.properties.accessControl.resource!"-"}` | The generator reads the legacy `abacResource` field. When the UI saves **Resource** or **Resource Map** only in `abacParameters`, **Default** shows `-`. | `-` |
| Chain → [Masking](../../../01__Chains/6__Masking/readme.md) | `<#list chain.masking.fields as field>` | Lists the fields configured on the **Masking** tab. | `${field.name}` |
| **Masking** → **Field** | `${field.name}` | Name of the masked field. | `customerName` |
| Empty list | `<#if chain.elements.withErrorHandling?size == 0>` | Tests whether a list is empty. The template controls what to print in that case. | `<#if chain.masking.fields?size == 0>No masked fields.</#if>` |

> ℹ️ **Document Preview** removes scripts, event handler attributes, and inline styles from HTML in the template output, while the downloaded `doc.md` keeps the output unchanged.

The catalog supplies `requestSchema` and `responseSchema` when it can load the selected operation. Use `?has_content` to check that a map exists and has entries before listing its keys.
This example lists response properties for each HTTP Service Call.

```ftl
<#list chain.elements.httpServiceCalls as sc>
## ${sc.name}

<#if sc.properties.responseSchema?has_content>
  <#list sc.properties.responseSchema?keys as responseCode>
    <#list sc.properties.responseSchema[responseCode]?keys as contentType>
      <#assign schema = sc.properties.responseSchema[responseCode][contentType]>
### ${responseCode} (${contentType})

      <#list schema.properties as property>
- ${property.name} (${property.type}, ${property.optionality})
      </#list>
    <#else>
### ${responseCode} (no content types)
    </#list>
  </#list>
<#else>
No response schemas.
</#if>
</#list>
```
