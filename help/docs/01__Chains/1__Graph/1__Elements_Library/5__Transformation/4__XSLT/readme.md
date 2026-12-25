# XSLT
## Description

---
**XSLT** element transforms the XML in the message body with an XSLT template and replaces the body with the result.
Headers and exchange properties stay unchanged. The `xsl:output` element of the template controls the output format.

A header or exchange property sets the value of a top-level `xsl:param` that has the same name. When a header and a
property share a name, the template receives the header value.

## User Interface

---
### "Parameters" Tab
| Parameter                          | Mandatory | Data Type | Description                                                                                                                                              | Sample                                       |
|------------------------------------|:----------|:----------|----------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------|
| Template name (path to local file) | M         | String    | Path to the template file inside **/tmp/chain_tmp/**. The element adds this folder to the value, so enter `file.xsl`, not `/tmp/chain_tmp/file.xsl`.     | file.xsl                                     |
| Name                               | M         | String    | Name of the element.                                                                                                                                     | Transform account data                       |
| Description                        | O         | String    | Free text field, that contains description of the element.                                                                                               | Utilizes the template from the temp storage. |

The template file must be in **/tmp/chain_tmp/** on the engine pod when the element first runs. Write it earlier in the
chain, for example with a [File Write](../../2__Files/3__File_Write/readme.md) element whose **File Name** matches
**Template name**.

## Constraints

---
- The message body must be well-formed XML. An empty body fails the element.
- The element supports XSLT 1.0. Templates that need XSLT 2.0 or 3.0 features, such as `xsl:for-each-group`, fail.

> ⚠️ The engine compiles the template when the element first runs and reuses the compiled version. If the chain later
> writes different content to the same file, the element still applies the first version. To apply a changed template,
> create a new snapshot of the chain and deploy it.
