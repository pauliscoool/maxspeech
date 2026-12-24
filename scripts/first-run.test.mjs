// node --test scripts/first-run.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { speechFor, suggestLanguage } from "../src/lib/firstRun.ts";

const CODES = "en es zh hi ar fr pt ru de ja ko it tr vi pl uk nl id th bg".split(" ");
const suggest = (system, lang, source = "country", moved = false) => suggestLanguage(system, { lang, source }, moved, CODES);

test("the choice on the website beats the PC", () => {
  assert.equal(suggest("de-DE", "uk", "download"), "uk");
  assert.equal(suggest("de-DE", "en", "download"), "en");
});

test("the PC's own language beats the country", () => assert.equal(suggest("pl-PL", "uk"), null));

test("the country decides for English and unknown PCs", () => {
  assert.equal(suggest("en-US", "uk"), "uk");
  assert.equal(suggest("sv-SE", "uk"), "uk");
  assert.equal(suggest("", "uk"), "uk");
});

test("without an answer the PC decides", () => {
  assert.equal(suggestLanguage("en-US", null, false, CODES), null);
  assert.equal(suggestLanguage("fr-CA", null, false, CODES), null);
});

test("junk is ignored", () => {
  for (const junk of ["", null, undefined, 7, {}, "xx", "UK", "../uk", "uk-UA"]) assert.equal(suggest("en-US", junk, "download"), null);
  assert.equal(suggest("en-US", "uk", null), null);
  assert.equal(suggestLanguage("en-US", {}, false, CODES), null);
});

test("a late answer never overrides", () => {
  assert.equal(suggest("en-US", "uk", "download", true), null);
  assert.equal(suggest("en-US", "uk", "country", true), null);
});

test("dictation follows the language", () => {
  const speech = [...CODES, "sv", "no"];
  assert.equal(speechFor("uk", speech), "uk");
  assert.equal(speechFor("sv-SE", speech), "sv");
  assert.equal(speechFor("nb-NO", speech), "no");
  assert.equal(speechFor("ka-GE", speech), null);
});
