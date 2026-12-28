# Service Call
## Description

---
**Service Call** is an element, that allows to invoke specified service, available within the instance or outside of it.

## User Interface

---
### "Endpoint" Tab
The tab is responsible for choosing service, its API specification and operation which will be invoked. All services configured in [Services](../../../../../02__Services/readme.md) are available for use.

Service Call supports operations from **Swagger/WSDL/AsyncAPI/GraphQL/Protobuf** specifications.

| Parameter           | Mandatory | Data Type | Description                                                                                                                                        | Sample           |
|---------------------|:----------|:----------|----------------------------------------------------------------------------------------------------------------------------------------------------|------------------|
| Integration Service | M         | List      | List with all services, available to be selected. Services without a single API specification won't be presented in the list.                      | Petstore         |
| API Specification   | M         | List      | List with specifications, grouped by specification groups.                                                                                         | v1.0.0           |
| Operation           | M         | List      | List with all operations, available for selected API Specification. In the Web UI, operations are listed by URL, then by method, and then by name. | GET /pet/{petId} |

Depending on the selected service, specification and operation, additional section(s) with parameters will appear:

- Path Parameters

| Parameter | Mandatory | Data Type | Description                                                                       | Sample                 |
|-----------|:----------|:----------|-----------------------------------------------------------------------------------|------------------------|
| Name      | O         | String    | Path parameter name.                                                              | petId                  |
| Value     | O         | String    | Path parameter value. Can be specified as exchangeProperty, constant or variable. | ${exchangeProperty.Id} |

- Query Parameters

| Parameter | Mandatory | Data Type | Description                                                                        | Sample |
|-----------|:----------|:----------|------------------------------------------------------------------------------------|--------|
| Name      | O         | String    | Query parameter name.                                                              | limit  |
| Value     | O         | String    | Query parameter value. Can be specified as exchangeProperty, constant or variable. | 10     |

> ℹ️ The checkbox **"Skip empty parameters"** is provided to allow users to omit any empty/null values for optional query parameters specified under http protocol based service operation. By default, this checkbox is disabled for all new and existing Service Call elements.

Parameters in sections below are either predefined for selected type of service or propagated from the other sources, such as Environment settings, etc.

The active environment address of an external service can use common or secured design-time variables. See [Variables](../../../../../03__Admin_Tools/2__Variables/readme.md).

> ℹ️ Parameter and its value, added to the element will override the one, specified on the environment, if parameter's name matches. If mentioned override is detected, parameter will be marked with label **"overridden"** in the table under element.


- Additional Parameters

| Parameter                  | Mandatory | Data Type | Description                                                                                                                                                     | Sample      |
|----------------------------|:----------|:----------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------|
| connectTimeout             | O         | String    | Determines the timeout in milliseconds until a connection is established.<br>**Default value:** 120000                                                          | 120000      |
| soTimeout                  | O         | String    | Defines the socket timeout in milliseconds, which is the timeout for waiting for data.<br>**Default value:** 120000                                             | 120000      |
| connectionRequestTimeout   | O         | String    | The timeout in milliseconds used when requesting a connection from the connection manager.<br>**Default value:** 120000                                         | 120000      |
| responseTimeout            | O         | String    | Determines the timeout in milliseconds until arrival of a response. Infinite timeout will be applied when zero value is specified.<br>**Default value:** 120000 | 120000      |
| deleteWithBody             | O         | Boolean   | Indicates that DELETE request contains body.                                                                                                                    | false       |
| getWithBody                | O         | Boolean   | Indicates that GET request contains body.                                                                                                                       | false       |
| reuseEstablishedConnection | O         | Boolean   | Enable ability to use same connection for multiple HTTP services requests.<br>**Default value:** false                                                          | false       |
| okStatusCodeRange          | O         | String    | HTTP and SOAP only. Status codes that count as success. See [success status codes](#redirects-and-success-status-codes).<br>**Default value:** 200-399                        | 200-299,304 |

- Kafka Parameters

| Parameter                     | Mandatory | Data Type | Description                                                                                                                                                                                                         | Sample                              |
|-------------------------------|:----------|:----------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------|
| topic                         | M         | String    | Name of the topic to use. On the consumer you can use comma to separate multiple topics. A producer can only send a message to a single topic.                                                                      | sample-kafka-topic                  |
| maas.classifier.name          | M         | String    | Topic classifier name. Parameter is only available for MaaS connection type.                                                                                                                                        | topic1-classifier                   |
| maas.classifier.namespace     | O         | String    | Specifies classifier namespace, that shall be used instead of default one. If left empty, default namespace will be utilized. Only works, when MaaS has a security permission rule to access a different namespace. | newNamespace                        |
| maas.classifier.tenantEnabled | M         | Boolean   | Checkbox enables "tenantId" field in classifier.<br>**Default value**: false                                                                                                                                        | false                               |
| maas.classifier.tenantId      | O         | String    | Specifies tenant unique identifier. If not specified, default value will be used. Only works, when **"maas.classifier.tenantEnabled"** is "true".                                                                   | d334cf82-11aa4vz9-a1a6-ba9f6aa06e09 |

- gRPC Parameters

| Parameter   | Mandatory | Data Type | Description                                                                | Sample |
|-------------|:----------|:----------|----------------------------------------------------------------------------|--------|
| synchronous | M         | Boolean   | Checkbox, that defines synchronicity of the service.<br>**Default:** false | false  |

> ⚠️ Service call via gRPC does not support sending of any custom headers.

- RabbitMQ Parameters

| Parameter            | Mandatory | Data Type | Description                                                                                               | Sample             |
|----------------------|:----------|:----------|-----------------------------------------------------------------------------------------------------------|--------------------|
| exchangeName         | M         | String    | The exchange name determines the exchange, produced messages will be sent to.                             | sample-exchange-v1 |
| maas.classifier.name | M         | String    | Vhost classifier name. Parameter is only available for MaaS connection type.<br>**Default value:** public | public             |

- GraphQL Query

| Parameter      | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                            | Sample        |
|----------------|:----------|:----------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------|
| Operation Name | O         | String    | The query or mutation name. Optional if query contains a single operation.                                                                                                                                                                                                                                             | GetTicketById |
| Query          | M         | String    | GraphQL query, required to be executed.<br><br>ℹ️ More than one query or mutation can be entered at the same time.                                                                                                                                                                                                     | N/A           |
| Variables JSON | O         | String    | The JsonObject instance, that contains the operation variables. Camel Exchange variables can also be used. <br><br>⚠️ The value may differ in session/microservice logs from the original request body, see the details on [Platform Logging](../../../../../06__Observability/1__Platform_Logging/readme.md#graphql). | N/A           |


<details open><summary>Query sample</summary>

```graphql
query getVehicle { 
    vehicles(count: $countvar) {
        id
        type
        modelCode
    }
}
```

**Variables:**

```json
{
    "countvar": 2
}
```

</details>

- Body
  Specifies the way of request body formation. Possible values:
  * **None** - removes the body from the message.
  * **Inherit** - passes the request body from Camel Exchange as is. Default option.
  * **multipart/form-data** - utilizes composite content type, built by specifying multiple pair of fields and their values:

| Parameter | Mandatory | Data Type | Description                                                                                                                       | Sample             |
|-----------|:----------|:----------|-----------------------------------------------------------------------------------------------------------------------------------|--------------------|
| Name      | M         | String    | Name of a section/part in the multipart message.                                                                                  | exchangeId         |
| MIME type | M         | List      | Customizable list with possible options of MIME types. This fields also allows entering the types, that do not exist in the list. | `application/json` |
| File name | O         | String    | When section contains a file, its name must be specified in this field.                                                           | ${exchangeId}.json |
| Value>    | M         | String    | Value of the section, depending on selected MIME type. When file is being sent, its content must be entered in bytes.             | ${bodyAs(byte[])}  |

* **application/x-www-form-urlencoded** - message is formed as one query string, where name/value pairs are separated by "&".  Generally used for small sized text-based payloads. When this option is selected, system allows to specify key\pair values via table:

| Parameter | Mandatory | Data Type | Description                                                                                                                                                           | Sample   |
|-----------|:----------|:----------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------|
| Name      | M         | String    | Specifies key name. Non-alphanumeric characters will be URL encoded.                                                                                                  | FieldOne |
| Value     | M         | String    | Specifies key-value. Non-alphanumeric characters will be URL encoded.<br><br>ℹ️ Large values must not be entered due to technical limitations of the encoding method. | ValueOne |

### "Prepare Request" Tab
The tab is responsible for choosing an action on receiving the request. Possible actions:
- **None** - no specific actions.
- **Scripting** - groovy script (specified in the code block) will be executed on request. More information is available in [Script](../../5__Transformation/1__Script/readme.md).
- **Mapper** - use the [Mapper](../../5__Transformation/2__Mapper/readme.md) to transform the message into the request that the service expects.

> ℹ️ For **GraphQL** and **Protobuf** specification there is no ability to select request body schema for mapping from the API Specification. Please, define it manually.

#### Element specific properties

Some element's details are stored in Camel Exchange properties** and available for usage locally via every "Scripting" module under the Service Call. Such properties (specific ones for the protocol) are listed in the next table (click on the expandable section below):

<details><summary>Service Call exchange properties</summary>

| Protocol    | Property name                           | Property description                                                                                                                                                                                                                                                                                                                       |
|-------------|-----------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **HTTP**    | serviceCallMethod                       | HTTP method                                                                                                                                                                                                                                                                                                                                |
| **HTTP**    | serviceCallSkipEmptyQueryParams         | Property indicates whether the "Skip empty query parameters" option in Service Call element is checked/unchecked.                                                                                                                                                                                                                          |
| **HTTP**    | serviceCallUrl                          | Constructed URL for HTTP call<br><br>ℹ️ If **"Skip empty query parameters"** option is checked, any query parameters specified will be excluded from the constructed URL.<br> In case above option is unchecked, all specified query parameters *(including parameters having null/empty values)* will be included in the constructed URL. |
| **HTTP**    | serviceCallAddress                      | Address part of URL, resolved from service environment                                                                                                                                                                                                                                                                                     |
| **HTTP**    | serviceCallPath                         | Path for operation with path parameters placeholders                                                                                                                                                                                                                                                                                       |
| **HTTP**    | `serviceCallQueryParameter_<parameter>` | Property for each query parameter, where `<parameter>` substring is a pure query param name (e.g. *serviceCallQueryParameter_limit*)                                                                                                                                                                                                       |
| **HTTP**    | `serviceCallPathParameter_<parameter>`  | Property for each path parameter, where `<parameter>` substring is a pure path param name (e.g. *serviceCallQueryParameter_orders*)                                                                                                                                                                                                        |
| **HTTP**    | `serviceCallParameter_<parameter>`      | Property for each additional service call parameter, where `<parameter>` substring is a pure parameter name (e.g. *serviceCallQueryParameter_connectTimeout*)                                                                                                                                                                              |
| **Kafka**   | serviceCallMethod                       | AsyncAPI operation method                                                                                                                                                                                                                                                                                                                  |
| **Kafka**   | serviceCallTopic                        | Kafka topic name                                                                                                                                                                                                                                                                                                                           |
| **Kafka**   | serviceCallBrokers                      | Kafka brokers                                                                                                                                                                                                                                                                                                                              |
| **Kafka**   | `serviceCallParameter_<parameter>`      | Property for each additional service call parameter, where `<parameter>` substring is a pure parameter name (e.g. *serviceCallQueryParameter_connectTimeout*)                                                                                                                                                                              |
| **AMQP**    | serviceCallMethod                       | AsyncAPI operation method                                                                                                                                                                                                                                                                                                                  |
| **AMQP**    | serviceCallExchange                     | RabbitMQ exchange name                                                                                                                                                                                                                                                                                                                     |
| **AMQP**    | serviceCallAddress                      | Server addresses                                                                                                                                                                                                                                                                                                                           |
| **AMQP**    | `serviceCallParameter_<parameter>`      | Property for each additional service call parameter, where `<parameter>` substring is a pure parameter name (e.g. *serviceCallQueryParameter_connectTimeout*)                                                                                                                                                                              |
| **gRPC**    | serviceCallMethod                       | Service method to call                                                                                                                                                                                                                                                                                                                     |
| **gRPC**    | serviceCallService                      | Service name                                                                                                                                                                                                                                                                                                                               |
| **gRPC**    | serviceCallAddress                      | Server address                                                                                                                                                                                                                                                                                                                             |
| **gRPC**    | `serviceCallParameter_<parameter>`      | Property for each additional service call parameter, where `<parameter>` substring is a pure parameter name (e.g. *serviceCallQueryParameter_connectTimeout*)                                                                                                                                                                              |
| **GraphQL** | serviceCallAddress                      | Server address                                                                                                                                                                                                                                                                                                                             |
| **GraphQL** | serviceCallMethod                       | HTTP method                                                                                                                                                                                                                                                                                                                                |
| **GraphQL** | serviceCallPath                         | Operation path                                                                                                                                                                                                                                                                                                                             |
| **GraphQL** | `serviceCallQueryParameter_<parameter>` | Property for each query parameter, where `<parameter>` substring is a pure query param name (e.g. *serviceCallQueryParameter_operationName*)                                                                                                                                                                                               |
| **GraphQL** | `serviceCallParameter_<parameter>`      | Property for each additional service call parameter, where `<parameter>` substring is a pure parameter name (e.g. *serviceCallQueryParameter_connectTimeout*)                                                                                                                                                                              |

</details>

### "Authorization" Tab
This tab allows to set up an authorization for service call.

Possible selectable options:
- **Inherit** - default option, that keeps exchange Authorization header and its value
- **None** - removes auth settings (removes Authorization header)
- **Basic Auth** - basic authorization with username and password
- **Bearer Token** - authorization with bearer token
- **M2M Token** - service call will put machine to machine token into Authorization header. For the HTTP and GraphQL protocols, when the environment enables sending Kubernetes tokens, the token is a Kubernetes service account token, and service call falls back to the IDP token if the target rejects it with **401 Unauthorized**. For details, see [Token Processing](../../../../../08__Features/2__Token_Processing/readme.md).

| Parameter | Mandatory | Data Type | Description                                                                                                      | Sample                    |
|-----------|:----------|:----------|------------------------------------------------------------------------------------------------------------------|---------------------------|
| Token     | O         | String    | Available for **"Bearer Token"** option. This field is supposed to contain a token.                              | ${exchangeProperty.token} |
| Username  | O         | String    | Available for **"Basic Auth"** option. This field is supposed to contain a username to be used in authorization. | #{username}               |
| Password  | O         | String    | Available for **"Basic Auth"** option. This field is supposed to contain a password to be used in authorization. | #{password}               |

### "Validations" Tab
This tab allows to set up schema validation(s) for service's response in order to instantly fail the chain without its further processing in case of receiving invalid response.
Validation(s) must be added for specific pair of code and content type, accessed by clicking "**Add**" button.
Only codes from range 200-299, which are **properly and fully described** in the response schema and have **JSON**-based content type are available for applying validations against.
Validation will only happen for service's response when a pair of HTTP code and content type in response fully matches with the settings, added under Validation tab, otherwise validation will be skipped.

### "Handle Validation Failure" Tab
This tab is specifically designed to control validation message format, that will be returned in case of validation failure. There are three options of handling, presented as values for "**Actions**" list:

- **Default** - default message will be presented in the response, when validation fails.
- **Mapper** - system shows mapper interface with default message structure in the source section. Customized message could be built within the target section if required.
- **Scripting** - system presents script box for custom message building.

### "Handle Response" Tab
The tab is responsible for configuring the handling logic based on response code, which can either be selected from list of predefined response codes in API Specification or new one (custom) can be created by entering the code number and clicking **`Enter`** button. Once it is defined, next actions become available for selection:
- **None** - no specific actions will be performed.
- **Scripting** - script, specified in the code block, will be executed for added code/range. Additional information is available in specialized section: [Script](../../5__Transformation/1__Script/readme.md).
- **Mapper** - use the [Mapper](../../5__Transformation/2__Mapper/readme.md) to transform the response for the selected status code or range.

> ℹ️ For **GraphQL** and **Protobuf** specification there is no ability to select response body schema for mapping from the API Specification. Please, define it manually.

#### Unmatched responses

A response is unmatched when the tab does not list its status code in any way, even with the **None** action. An unmatched `4XX` or `5XX` response outside the [success range](#redirects-and-success-status-codes) fails the chain with [CIP-0104](../../../../../07__Troubleshooting/1__Error_Reference/readme.md), including when the call has no handlers. To handle every unmatched response instead, add the **Default** code, which is available for HTTP, SOAP, and GraphQL calls.

> ⚠️ A ["Handle Validation Failure" tab](#handle-validation-failure-tab) script or mapping is the exception: its result is kept and nothing is rethrown.

#### Redirects and success status codes

For HTTP and SOAP calls, **Service Call** follows redirects and passes the final status code to the response handler. For example, if a `301` redirects to a resource that returns `200`, the handler receives `200`.

A final status code in the success range makes the request attempt successful: the call is not retried, and the code alone does not fail the chain. The default range is `200-399`, so it includes a final `3xx` response, such as `304 Not Modified` or `300 Multiple Choices` without a `Location` header.

To change the range, add the `okStatusCodeRange` parameter to **Additional Parameters** on the **"Endpoint"** tab, or to the properties of the service's active environment. Enter comma-separated codes and ranges without spaces, such as `200-299,304`. Your value replaces the whole default range.

A status code outside the range makes the attempt fail:

| Status code  | Retried up to **Retry count** times | Result after the last attempt                                           |
|--------------|:------------------------------------|-------------------------------------------------------------------------|
| `2xx`, `3xx` | Yes                                 | The chain continues, and the session ends as **Completed with Errors**. |
| `4xx`        | No                                  | An [unmatched](#unmatched-responses) response fails the chain.          |
| `5xx`        | Yes                                 | An [unmatched](#unmatched-responses) response fails the chain.          |

> ℹ️ To apply the default or a new `okStatusCodeRange` value to an already deployed chain, create a new [snapshot](../../../../2__Snapshots/readme.md) and deploy it.

### "Parameters" Tab
The tab is responsible for configuring common Service call parameters.

| Parameter               | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               | Sample                                  |
|-------------------------|:----------|:----------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------|
| Retry count             | M         | Number    | Specifies the number of retries for the call before it is considered to be failed.<br><br>⚠️ "Retry count" does not apply to `4xx` responses.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             | 1                                       |
| Retry delay (ms)        | M         | Number    | Specifies delay between retries in milliseconds.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | 2000                                    |
| Receive correlation id  | M         | Boolean   | Checkbox, that enables ability to define correlation id.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | N/A                                     |
| Correlation Id Position | C         | List      | Position of correlation id in request. Possible values:<ul><li>Header</li><li>Body</li></ul>Visible if **"Receive correlation id"** checkbox is marked.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Header                                  |
| Correlation Id Key      | C         | String    | The exact name of the header or body parameter, that holds correlation id value.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | correlationIdKey                        |
| Propagate context       | M         | Boolean   | Checkbox, that defines if context to [special ("Technical") headers](https://github.com/Netcracker/qubership-core-java-libs/blob/main/core-context-propagation/README.md) before sending message will be propagated or not.<ul><li>If **checked** (default): context to this call will be propagated, which will lead to the reinstatement of all technical headers, that are stored in context.</li><li>If **unchecked**: call propagation will be switched off, hence values of technical headers, that are stored in the context won't be reinstated.</li></ul>Additionally, when **"Propagate context"** is checked, **"Override Technical Context Headers"** table becomes available to the user. This table allows to override the value for the specific header, that has been propagated from context. <br><br>ℹ️ For the actual list of technical headers, please, contact system administrator. | N/A                                     |
| Name                    | M         | String    | Name of the element.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | Get Session Status                      |
| Description             | O         | String    | Free text field, that contains description of the element.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                | Service call to the sessions management |


## Constraints

---
- Header ```Authorization``` will be removed by the system before sending the message to the Kafka or RabbitMQ services.
- For GraphQL calls, the outgoing request body cannot be overridden through the **Prepare Request** tab. The body is constructed from **Query**, **Operation Name**, and **Variables JSON** on the **Endpoint** tab.
- For external HTTP calls, the Kubernetes egress route contains the resolved hostname and port. If a secured variable supplies the environment address, the route can also contain its path.
