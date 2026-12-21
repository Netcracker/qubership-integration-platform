package org.qubership.integration.platform.util;

import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.XmlStreamReader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;

/**
 * Stores XML in the existing source text field. A prefix outside the XML grammar marks Base64
 * bytes when UTF-8 text cannot preserve the original encoding or byte order mark.
 */
public final class XmlSourceEncoding {
    private static final String BYTES_PREFIX = "\u001EXML:";
    private static final String BOM = "\uFEFF";

    private XmlSourceEncoding() {
    }

    public static boolean isXmlFile(String fileName) {
        String extension = FilenameUtils.getExtension(fileName);
        return "wsdl".equalsIgnoreCase(extension) || "xsd".equalsIgnoreCase(extension) || "xml".equalsIgnoreCase(extension);
    }

    public static String fromBytes(byte[] bytes) throws IOException {
        try (XmlStreamReader reader = openReader(bytes)) {
            if (StandardCharsets.UTF_8.name().equals(reader.getEncoding())) {
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            }
            String text = IOUtils.toString(reader);
            return Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8))
                    ? text : BYTES_PREFIX + Base64.getEncoder().encodeToString(bytes);
        }
    }

    public static boolean requiresOriginalEncoding(String source) {
        return source.startsWith(BYTES_PREFIX);
    }

    public static byte[] toBytes(String source) {
        return requiresOriginalEncoding(source)
                ? Base64.getDecoder().decode(source.substring(BYTES_PREFIX.length()))
                : source.getBytes(StandardCharsets.UTF_8);
    }

    public static String sourceText(String source) {
        return requiresOriginalEncoding(source) ? decode(source) : source;
    }

    /** Keeps the XML declaration consistent with parsers that receive UTF-8 bytes. */
    public static String parserText(String source) {
        String text = sourceText(source);
        if (text.startsWith(BOM)) {
            text = text.substring(BOM.length());
        }
        Matcher declaration = XmlStreamReader.ENCODING_PATTERN.matcher(text);
        if (declaration.lookingAt()) {
            return text.substring(0, declaration.start(1) + 1) + "UTF-8" + text.substring(declaration.end(1) - 1);
        }
        return text;
    }

    private static String decode(String source) {
        try (XmlStreamReader reader = openReader(toBytes(source))) {
            return IOUtils.toString(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static XmlStreamReader openReader(byte[] bytes) throws IOException {
        return XmlStreamReader.builder().setByteArray(bytes).setLenient(false).get();
    }
}
