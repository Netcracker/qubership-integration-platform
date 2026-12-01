import { Uri } from "vscode";
import { fileApi } from "../../response/file/fileApiProvider";
import { parseStructuredContent } from "./structuredContentParser";

/**
 * Utility class for parsing JSON and YAML content
 */
export class ContentParser {
  /**
   * Parse content as JSON or YAML
   * Tries JSON first, then YAML if JSON parsing fails
   */
  static parseContent(content: string): any {
    return parseStructuredContent(content);
  }

  /**
   * Parse content as JSON or YAML with custom error handling
   */
  static parseContentWithErrorHandling(
    content: string,
    parserName: string,
  ): any {
    try {
      return this.parseContent(content);
    } catch (error) {
      console.error(`[${parserName}] Error parsing content:`, error);
      throw new Error(
        `Failed to parse ${parserName} specification: ${error instanceof Error ? error.message : "Unknown error"}`,
      );
    }
  }

  /**
   * Read and parse a JSON or YAML file, passing the source text to `onSource` when supplied.
   */
  static async parseContentFromFile(
    fileUri: Uri,
    onSource?: (source: string) => void,
  ): Promise<any> {
    const content = await fileApi.readFileContent(fileUri);
    onSource?.(content);
    return this.parseContent(content);
  }
}
