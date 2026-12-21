# Qubership Integration Visual Studio Code Extension

This is Visual Studio Code extension based
on [Qubership Integration Platform - UI](../ui)
project to manipulate chain configurations offline. To run configurations you still need the other part
of [Qubership Integration Platform](../README.md).

## API file format

For Runtime Catalog 1.8 or 1.9, set `cipExtension.apiFormat` to `legacy` in `.vscode/settings.json`.
Save WSDL and XSD files as UTF-8 for legacy imports.
The default, `auto`, follows the existing group when you add a version. It uses the current format for a service
with no groups. Changing the setting does not convert existing files.
See [Choosing an API file format in VS Code](../help/docs/02__Services/readme.md#choosing-an-api-file-format-in-vs-code).

## Build

This application should be built by Visual Studio Code itself (usually F5 hotkey at opened project in Visual Studio Code).

## Tests

Run `npm run test:unit` for the Jest suite and `npm run test:integration` for the integration tests, which run in
VS Code for the Web and need the upstream builds from `npm run prepare-deps`.

The editors' webviews are covered by the `vscode` project of the end-to-end suite. Run it from `e2e/` with
`npm test -- --project=vscode`; it needs no stack and builds what it needs. See
[The `vscode` project](../e2e/README.md#the-vscode-project).

## Contribution

For the details on contribution, see [Contribution Guide](../CONTRIBUTING.md). For details on reporting of security issues
see [Security Reporting Process](../SECURITY.md).

Commits and pool requests should follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/) strategy.

## Licensing

This software is licensed under Apache License Version 2.0. License text is located in [LICENSE](../LICENSE) file.

## Additional Resources

- [Qubership Integration Platform](../README.md) — core deployment
  guide.
