# Masking

Mask sensitive values in logs and sessions by specifying field names on the chain's [Logging](../5__Logging/readme.md) tab.
The **Field** column lists the names to mask. To find a field, enter its name in **Search masked fields...**.

## Configure masked fields

1. Open the chain's **Logging** tab.
2. Select **Override default properties** to edit the chain's settings.
3. Select **Enable logging masking**.
4. Edit the list of masked fields.
   - To add a field, click ![Add new masked field](img/plus.svg), then click the blank cell in the **Field** column and enter a name.
   - To rename a field, click its name and enter the new name.
   - To remove fields, select their checkboxes and click ![Delete selected masked fields](img/delete.svg).
5. Click **Apply** to save the settings. The changes take effect without redeploying the chain.

To restore the default logging settings and masked fields, clear **Override default properties** and click **Apply**.

## Masking rules

The engine masks matching values in headers, exchange properties, and the message body. It replaces each matching value with six asterisks (`******`).

- Masking supports primitive values and arrays of primitive values at any nesting level. If a field name occurs more than once, the engine masks all matching values.
- For message bodies, the `Content-Type` header must specify `application/json`, `application/xml`, `text/xml`, `application/soap+xml`, `application/json-patch+json`, or `application/x-www-form-urlencoded`.
- When the *Content-Type* header holds several values, such as `application/json` and `application/json;charset=UTF-8`, body masking uses the first value. If that value is not a valid content type, the session and the log record the body without masking, and the engine logs the warning `Failed to parse content type for sessions logging`.
- Masking also applies to session data sent to Graylog.
- Restoring a chain snapshot retains the chain's current masked fields.
- A sub-chain invoked through [Chain Call](../1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) combines its own masked fields with those inherited from the parent chain.

## Data storage

Runtime Catalog stores masked field names in each chain's runtime configuration in Consul.

## Configuration

By default, Runtime Catalog omits `content.maskedFields` from chain exports. Set `cip.export.include-masked-fields-in-chain` to `true` to include the chain's masked fields from Consul. Each entry contains only `name`. A chain with no masked fields of its own exports an empty list.

By default, Runtime Catalog applies `content.maskedFields` from the archive after the chain import commits. The list replaces the chain's masked fields in Consul. An empty list clears them. Omitting the field preserves them. To preserve the chain's masked fields on every import, set `cip.import.update-masked-fields-in-consul` to `false`.

---
