package com.anthropic.claudecode.eclipse.tools;

import java.io.File;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IURIEditorInput;

import com.anthropic.claudecode.eclipse.editor.EditorParts;
import com.google.gson.JsonObject;

final class EditorUtils {

    private EditorUtils() {}

    static String getFilePath(IEditorInput input) {
        return EditorParts.pathOf(input);
    }

    /**
     * Whether {@code input} is the file at {@code path}: a disk path, or what
     * {@link #getFilePath} reports for the input. Compared as paths rather than text. A file
     * opened from outside the workspace is reported as its URI's path, which on Windows
     * ({@code /C:/notes.txt}) is no path at all, so its URI is what gives its disk path here.
     */
    static boolean isFile(IEditorInput input, String path) {
        if (input instanceof IURIEditorInput uriInput && !(input instanceof IFileEditorInput)) {
            URI uri = uriInput.getURI();
            if (uri == null) return false;
            // Another file system's path may also be one on this disk, which is another file.
            if (!"file".equalsIgnoreCase(uri.getScheme())) return path.equals(uri.getPath());
            return same(diskPath(uri), path);
        }
        String editorPath = getFilePath(input);
        if (editorPath == null) return false;
        return editorPath.equals(path)
                || !EditorParts.isNonDiskPath(editorPath) && same(diskPath(editorPath), path);
    }

    private static boolean same(Path editorPath, String path) {
        return editorPath != null && editorPath.equals(diskPath(path));
    }

    private static Path diskPath(URI uri) {
        try {
            return Path.of(uri).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;   // Not one this disk can have.
        }
    }

    private static Path diskPath(String path) {
        // "/C:/notes.txt", as getFilePath reports it.
        boolean uriPath = File.separatorChar == '\\' && path.matches("/[A-Za-z]:(?s:.*)");
        try {
            return Path.of(uriPath ? path.substring(1) : path).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * Get a string param trying snake_case first, then camelCase.
     * Claude Code's hardcoded param names may use either convention.
     */
    static String getString(JsonObject params, String snakeCase, String camelCase) {
        if (params.has(snakeCase)) return params.get(snakeCase).getAsString();
        if (params.has(camelCase)) return params.get(camelCase).getAsString();
        return null;
    }

    static String requireString(JsonObject params, String snakeCase, String camelCase) {
        String val = getString(params, snakeCase, camelCase);
        if (val == null) throw new IllegalArgumentException("Missing required param: " + snakeCase + " or " + camelCase);
        return val;
    }

    static int getInt(JsonObject params, String snakeCase, String camelCase, int defaultVal) {
        if (params.has(snakeCase)) return params.get(snakeCase).getAsInt();
        if (params.has(camelCase)) return params.get(camelCase).getAsInt();
        return defaultVal;
    }
}
