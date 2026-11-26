package com.happygame137.androidrdp;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

/** Exposes only the folder mounted as Phone in an opted-in RDP session. */
public final class LocalDocuments extends DocumentsProvider {
    static final String ROOT = ".";
    private static final String TITLE = "RDP 本地文件";
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE};

    static File directory(Context context) throws IOException {
        File folder = new File(context.getFilesDir(), "rdp-local-files");
        if (!folder.isDirectory() && !folder.mkdir() && !folder.isDirectory()) {
            throw new IOException("Cannot create local file folder");
        }
        return folder.getCanonicalFile();
    }

    @Override public boolean onCreate() {
        return true;
    }

    @Override public Cursor queryRoots(String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, ROOT).add(Root.COLUMN_DOCUMENT_ID, ROOT)
                .add(Root.COLUMN_TITLE, TITLE).add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_ICON, getContext().getApplicationInfo().icon)
                .add(Root.COLUMN_AVAILABLE_BYTES, resolve(ROOT).getUsableSpace());
        return cursor;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        addDocument(cursor, documentId, resolve(documentId));
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        File[] children = resolve(parentId).listFiles();
        if (children == null) {
            throw new FileNotFoundException("Cannot list folder");
        }
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        for (File child : children) {
            String id = ROOT.equals(parentId) ? child.getName() : parentId + "/" + child.getName();
            try {
                addDocument(cursor, id, resolve(id));
            } catch (FileNotFoundException ignored) {
                // The remote session can remove a file while Android is listing it.
            }
        }
        cursor.setNotificationUri(getContext().getContentResolver(), childrenUri(parentId));
        return cursor;
    }

    @Override public boolean isChildDocument(String parentId, String documentId) {
        try {
            return resolve(documentId).getPath().startsWith(resolve(parentId).getPath() + File.separator);
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File file = resolve(documentId);
        if (!file.isFile()) {
            throw new FileNotFoundException("Not a file");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override public String createDocument(String parentId, String mimeType, String displayName)
            throws FileNotFoundException {
        File parent = resolve(parentId);
        if (!parent.isDirectory() || displayName.isEmpty() || displayName.equals(".") || displayName.equals("..")
                || displayName.indexOf('/') >= 0 || displayName.indexOf('\\') >= 0
                || displayName.chars().anyMatch(Character::isISOControl)) {
            throw new FileNotFoundException("Invalid file name");
        }
        boolean folder = Document.MIME_TYPE_DIR.equals(mimeType);
        int dot = folder ? -1 : displayName.lastIndexOf('.');
        String stem = dot > 0 ? displayName.substring(0, dot) : displayName;
        String extension = dot > 0 ? displayName.substring(dot) : "";
        for (int i = 0; i < 100; i++) {
            String name = i == 0 ? displayName : stem + " (" + i + ")" + extension;
            File file = new File(parent, name);
            try {
                if (folder ? file.mkdir() : file.createNewFile()) {
                    notifyChildren(parentId);
                    return ROOT.equals(parentId) ? name : parentId + "/" + name;
                }
                if (!file.exists()) {
                    break;
                }
            } catch (IOException e) {
                throw new FileNotFoundException("Cannot create file");
            }
        }
        throw new FileNotFoundException("Cannot create file");
    }

    @Override public void deleteDocument(String documentId) throws FileNotFoundException {
        if (ROOT.equals(documentId) || !resolve(documentId).delete()) {
            throw new FileNotFoundException("Cannot delete file or folder");
        }
        int separator = documentId.lastIndexOf('/');
        notifyChildren(separator < 0 ? ROOT : documentId.substring(0, separator));
    }

    private File resolve(String id) throws FileNotFoundException {
        try {
            File root = directory(getContext());
            if (ROOT.equals(id)) {
                return root;
            }
            File file = new File(root, id);
            if (file.equals(file.getCanonicalFile()) && file.getPath().startsWith(root.getPath() + File.separator)
                    && file.exists()) {
                return file;
            }
        } catch (IOException ignored) {
            // Report unavailable documents through the provider API.
        }
        throw new FileNotFoundException("Document unavailable");
    }

    private void addDocument(MatrixCursor cursor, String id, File file) {
        boolean directory = file.isDirectory();
        String name = ROOT.equals(id) ? TITLE : file.getName();
        int dot = name.lastIndexOf('.');
        String mime = directory ? Document.MIME_TYPE_DIR : MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT));
        int flags = directory ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (!ROOT.equals(id)) {
            flags |= Document.FLAG_SUPPORTS_DELETE;
        }
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
                .add(Document.COLUMN_FLAGS, flags).add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
                .add(Document.COLUMN_SIZE, directory ? null : file.length())
                .add(Document.COLUMN_MIME_TYPE, mime == null ? "application/octet-stream" : mime);
    }

    private android.net.Uri childrenUri(String parentId) {
        return DocumentsContract.buildChildDocumentsUri(getContext().getPackageName() + ".documents", parentId);
    }

    private void notifyChildren(String parentId) {
        getContext().getContentResolver().notifyChange(childrenUri(parentId), null);
    }
}
