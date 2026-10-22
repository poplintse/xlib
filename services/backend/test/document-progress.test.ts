import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { documentLocatorSchema, documentProgress, documentSyncSchema } from "../src/document-progress.js";

describe("typed document contract", () => {
  it("matches Android and Swift original-file and coordinate fixtures", () => {
    const vectors = JSON.parse(readFileSync(new URL("../../../contracts/fixtures/documents/coordinates.json", import.meta.url), "utf8")) as { file: string; bookHash: string; fileSize: number; locator: unknown; progress: number }[];
    for (const vector of vectors) {
      const bytes = readFileSync(new URL(`../../../contracts/fixtures/documents/${vector.file}`, import.meta.url));
      expect(createHash("sha256").update(bytes).digest("hex")).toBe(vector.bookHash);
      expect(bytes.length).toBe(vector.fileSize);
      expect(documentProgress(documentLocatorSchema.parse(vector.locator))).toBeCloseTo(vector.progress, 9);
    }
  });
  it("derives progress from page/content coordinates rather than binary file size", () => {
    expect(documentProgress(documentLocatorSchema.parse({ format: "pdf", version: 1, page: 2, pageCount: 4, y: .5 }))).toBe(.625);
    expect(documentProgress(documentLocatorSchema.parse({ format: "epub", version: 1, resource: "OEBPS/a.xhtml", spineIndex: 1, spineCount: 3, textOffset: 30, textLength: 60 }))).toBe(.5);
  });
  it("rejects unknown versions, invalid coordinates and unsafe package resources", () => {
    for (const locator of [
      { format: "pdf", version: 2, page: 0, pageCount: 1, y: 0 },
      { format: "pdf", version: 1, page: 1, pageCount: 1, y: 0 },
      { format: "pdf", version: 1, page: 0, pageCount: 1, y: Infinity },
      { format: "epub", version: 1, resource: "../private", spineIndex: 0, spineCount: 1, textOffset: 0, textLength: 1 },
      { format: "epub", version: 1, resource: "a.xhtml", spineIndex: 0, spineCount: 1, textOffset: 2, textLength: 1 },
    ]) expect(documentLocatorSchema.safeParse(locator).success).toBe(false);
  });
  it("rejects duplicate identities and data outside the progress contract", () => {
    const item = { bookHash: "a".repeat(64), fileSize: 100, locator: { format: "pdf", version: 1, page: 0, pageCount: 2, y: 0 }, readAtMs: 10 };
    expect(documentSyncSchema.safeParse({ items: [item] }).success).toBe(true);
    expect(documentSyncSchema.safeParse({ items: [item, item] }).success).toBe(false);
    expect(documentSyncSchema.safeParse({ items: [{ ...item, password: "must-not-be-sent" }] }).success).toBe(false);
    expect(documentSyncSchema.safeParse({ items: [{ ...item, title: "must-not-be-sent" }] }).success).toBe(false);
  });
});
