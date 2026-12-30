// ContentLinkDrawerTest under node: agenda's content-link extension is copied next to this file.
import assert from 'node:assert/strict';

let app;
const emitted = [];
globalThis.eXo = {env: {portal: {language: 'en'}}};
globalThis.document = {addEventListener() {}};
globalThis.Vue = {
  createApp: component => {
    app = component;
    component.mounted();
  },
  prototype: {$utils: {includeExtensions() {}}},
};
const {initAgendaApp} = await import('./extensions.mjs');
await initAgendaApp({loadLanguageAsync: async () => ({})});
const page = {$root: {$emit: (...event) => emitted.push(event)}};

// an event by its id, a date of a series by the series and itself
for (const [detail, id, date] of [[7, 7, undefined], ['7', '7', undefined],
  ['4@2027-02-08T09:00:00.000Z', '4', '2027-02-08T09:00:00.000Z']]) {
  emitted.length = 0;
  app.methods.openAgendaEvent.call(page, {detail});
  assert.deepEqual(emitted, [['agenda-event-details-by-id', id, date]], String(detail));
}

console.log('OK');
