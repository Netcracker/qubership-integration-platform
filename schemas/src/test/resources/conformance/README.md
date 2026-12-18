# Operation schema conformance

Each directory contains a source contract and expected operation data. The Java and TypeScript
tests read the same fixtures. They locate operations by the source name, method, and path, since
the persisted IDs come from the import.

An expectation can record the request and response schemas as JSON. When the parsers express
the same constraints in different JSON structures, use `schemaExamples` with shared values
that both validators must accept or reject. Specify the media type and, for a response,
the status code.

An `operations.saved.json` fixture holds historical GraphQL locators and their stored
SDL. Read the operations with both their original field names and their SDL paths.
The replacement source checks that an operation with the same name cannot stand in
for a missing saved field.

The OpenAPI, AsyncAPI, GraphQL, Protobuf, and WSDL fixtures come from the operation schema
conformance corpus in PR #556. The multi-file OpenAPI contract resolves its request schema
through the adjacent `schemas.yaml`.
