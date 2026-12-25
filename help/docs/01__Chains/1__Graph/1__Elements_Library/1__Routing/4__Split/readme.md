# Split
## Description

---
**Split** component is intended to split the chain processing into several branches and aggregate the results of all branches into one Exchange again. The branches run in parallel, and each branch gets a copy of the incoming Exchange.

- **Body**: the bodies of all branches, **Main Split Element** included, are combined into one JSON object keyed by **Split Name**. A JSON body is nested as JSON, and any other body as a string. For example, branches named `main` and `audit` can produce `{"main": {"id": 1}, "audit": "done"}`.
- **Headers**
   - Headers from **Main** Split Element are aggregated as-is, without any prefixes.
   - Headers from **every** Split Element with the selected **Propagate headers** checkbox are aggregated with the branch's name as a prefix, separated with a dot.
   - Headers that a Split Element with the cleared checkbox adds or changes are discarded.
   - If at least one branch completes successfully, the `CamelHttpResponseCode` header is set to `200` after the Split element, even if a branch set another value.
- **Properties**
   - Properties from **Main** Split Element are aggregated as-is, without any prefixes.
   - Properties from **every** Split Element with the selected **Propagate properties** checkbox are aggregated with the branch's name as a prefix, separated with a dot.
   - Properties that a Split Element with the cleared checkbox adds or changes are discarded.

> ⚠️ Removals do not depend on the checkboxes. A header or property is missing after the Split element only if the first merged branch removed it. **Main Split Element** is merged first, then the Split Elements in an order you cannot choose, regardless of which branch finishes first. A branch that fails or exceeds the **Timeout** is not merged.

## User Interface

---
### "Parameters" Tab (Split)
| Parameter         | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                          | Sample                                            |
|-------------------|:----------|:----------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------|
| Timeout           | O         | Number    | Time limit in milliseconds for all parallel split branches to complete. `0` means no limit. When the limit expires, the Split element continues without the results of the unfinished branches and does not fail, even if **Stop On Exception** is selected. When left empty, default value will be applied.<br>**Default value:** 0 | 10000                                             |
| Stop On Exception | O         | Boolean   | Checkbox. Defines what happens when one of the **Split branches** fails: <ul><li>**checked** - the whole **Split** element fails, and the process stops.</li><li>**unchecked** - the failure of a branch does not lead to the failure of the whole **Split** element.</li></ul>**Default value:** checked                            | N/A                                               |
| Name              | M         | String    | Name of the Split container element.                                                                                                                                                                                                                                                                                                 | Split customer onboarding and quotation processes |
| Description       | O         | String    | Free text field for element description.                                                                                                                                                                                                                                                                                             | Description text                                  |

### "Parameters" Tab (Main Split Element)
Main Split Element is the main branch. Its headers and properties are always propagated, without prefixes.

| Parameter   | Mandatory | Data Type | Description                                                                                                                                                                                                                                                      | Sample                        |
|-------------|:----------|:----------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| Split Name  | M         | String    | Defines the name of the branch, which is also its key in the aggregated body.<br><br>⚠️ Use a different name for every branch of the Split element: the product does not check it, and branches with the same name overwrite each other. Spaces are not allowed. | Subchain1                     |
| Name        | M         | String    | Name of the Main Split branch element.                                                                                                                                                                                                                           | Branch for creating a user    |
| Description | O         | String    | Free text field for element description.                                                                                                                                                                                                                         | Create user for the new sales |

### "Parameters" Tab (Split Element)
| Parameter            | Mandatory | Data Type | Description                                                                                                                                                                                                                                                      | Sample                        |
|----------------------|:----------|:----------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| Split Name           | M         | String    | Defines the name of the branch, which is also its key in the aggregated body.<br><br>⚠️ Use a different name for every branch of the Split element: the product does not check it, and branches with the same name overwrite each other. Spaces are not allowed. | Subchain1                     |
| Propagate headers    | O         | Boolean   | Checkbox, that enables propagation of headers from this branch to the aggregated exchange object.<br>**Default value:** unchecked                                                                                                                                | N/A                           |
| Propagate properties | O         | Boolean   | Checkbox, that enables propagation of properties from this branch to the aggregated exchange object.<br>**Default value:** unchecked                                                                                                                             | N/A                           |
| Name                 | M         | String    | Name of the Split branch element.                                                                                                                                                                                                                                | Branch for creating a user    |
| Description          | O         | String    | Free text field for element description.                                                                                                                                                                                                                         | Create user for the new sales |

## Constraints

---
Please consider next constraints:
- Split must have at least one Split Element and can have at most one Main Split Element. A new Split element contains one of each.
- Every Main Split Element and Split Element must contain at least one element, otherwise you cannot create a snapshot of the chain.
- When split branch fails, all processing data within this branch, including headers, properties and body will be erased. This means, that there won't be any ability to refer to this data outside of the split element.
- If no branch completes successfully and the Split element does not fail, the Exchange keeps the body it had before the Split element.
