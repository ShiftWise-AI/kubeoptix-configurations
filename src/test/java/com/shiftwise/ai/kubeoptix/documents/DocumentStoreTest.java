package com.shiftwise.ai.kubeoptix.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

class DocumentStoreTest {
    @TempDir
    Path directory;

    @Test
    void survivesRestartWithRelationshipsAndIgnoresIncompleteTemporaryFile() throws Exception {
        DocumentStore first = store();
        UUID authorId = first.transaction(true, () -> {
            Author author = new Author();
            author.name = "Author";
            first.add(author);
            Document document = new Document();
            document.documentName = "report";
            document.author = author;
            first.add(document);
            return author.id;
        });
        Files.writeString(directory.resolve(".documents-incomplete.tmp"), "{");

        DocumentStore restarted = store();
        restarted.transaction(false, () -> {
            Author author = restarted.state().authors.get(authorId);
            assertEquals("Author", author.name);
            assertSame(author, restarted.state().documents.get("report").author);
            return null;
        });
    }

    @Test
    void failedMutationDoesNotPublishPartialState() throws Exception {
        DocumentStore store = store();
        store.transaction(true, () -> {
            Author author = new Author();
            author.name = "Original";
            store.add(author);
            return null;
        });
        byte[] before = Files.readAllBytes(directory.resolve("documents.json"));
        assertThrows(IllegalArgumentException.class, () -> store.transaction(true, () -> {
            store.state().authors.clear();
            throw new IllegalArgumentException("failure");
        }));
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(directory.resolve("documents.json")));
        DocumentStore restarted = store();
        assertEquals(1, restarted.transaction(false, () -> restarted.state().authors.size()));
    }

    @Test
    void serializesConcurrentWritersAcrossStoreInstances() throws Exception {
        DocumentStore first = store();
        DocumentStore second = store();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> {
                addAuthor(first, "one");
                return null;
            });
            var two = executor.submit(() -> {
                addAuthor(second, "two");
                return null;
            });
            one.get();
            two.get();
        }
        DocumentStore restarted = store();
        assertEquals(2, restarted.transaction(false, () -> restarted.state().authors.size()));
    }

    @Test
    void rejectsSymlinkAndDisappearingStorage() throws Exception {
        Path outside = Files.createTempFile("document-store-outside-", ".json");
        try {
            Files.createSymbolicLink(directory.resolve("documents.json"), outside);
            DocumentStore store = store();
            assertThrows(DocumentApiException.class, () -> store.transaction(false, () -> null));
            Files.delete(directory.resolve("documents.json"));
            store.transaction(true, () -> null);
            Files.delete(directory.resolve("documents.json"));
            assertThrows(DocumentApiException.class, () -> store.transaction(true, () -> null));
            assertFalse(Files.exists(directory.resolve("documents.json")));
        } finally {
            Files.delete(outside);
        }
    }

    @Test
    void rejectsStaleWritesWithoutOverwritingExternalChanges() throws Exception {
        DocumentStore store = store();
        store.transaction(true, () -> null);
        Path file = directory.resolve("documents.json");
        String external = Files.readString(file) + " ";
        DocumentApiException failure = assertThrows(DocumentApiException.class, () -> store.transaction(true, () -> {
            Files.writeString(file, external);
            return null;
        }));
        assertEquals(503, failure.status());
        assertEquals(external, Files.readString(file));
    }

    private DocumentStore store() {
        DocumentStore store = new DocumentStore();
        store.configurationDirectory = directory.toString();
        store.mapper = new ObjectMapper().findAndRegisterModules();
        return store;
    }

    private static void addAuthor(DocumentStore store, String name) throws Exception {
        store.transaction(true, () -> {
            Author author = new Author();
            author.name = name;
            store.add(author);
            return null;
        });
    }
}
