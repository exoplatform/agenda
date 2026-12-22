/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.notification.builder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;

import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.model.PluginKey;

import groovy.text.GStringTemplateEngine;
import groovy.text.Template;

/**
 * The template of a notification plugin is read and compiled by the first call
 * that finds it, shared by the following ones, and read again by the next call
 * when it could not be read, is blank or does not compile. The loader counts
 * its reads, and the templates are compiled by the Groovy engine the builders
 * use.
 */
class CompiledTemplateTest {

  private static final String   TEMPLATE_PATH = "war:/conf/agenda/templates/notification/mail/Test.gtmpl";

  private static final String   GREETING      = "Hello ${name}<% if (guest) { %> (guest)<% } %>";

  private static final PluginKey KEY          = PluginKey.key("TestPlugin");

  @Test
  void theTemplateIsReadAndCompiledOnceOverSeveralNotifications() {
    CountingLoader loader = new CountingLoader(GREETING);
    CompiledTemplate compiledTemplate = compiledTemplate(loader);

    Template first = compiledTemplate.get();
    Template second = compiledTemplate.get();
    Template third = compiledTemplate.get();

    assertNotNull(first);
    assertSame(first, second);
    assertSame(first, third);
    assertEquals(1, loader.reads.get());
    assertEquals(List.of(TEMPLATE_PATH), loader.paths);
  }

  @Test
  void theOutputOfEachNotificationIsThatOfAFreshCompilation() throws Exception {
    CompiledTemplate compiledTemplate = compiledTemplate(new CountingLoader(GREETING));
    Map<String, Object> ann = Map.of("name", "Ann", "guest", false);
    Map<String, Object> bob = Map.of("name", "Bob", "guest", true);

    // a template that only reads its context, rendered with immutable contexts
    // through one kept template, gives what a fresh compilation gives for each
    // context, whichever the order they come in; what a rendering assigns is
    // pinned by aVariableOneRenderingAssignsIsNotSeenByTheNext
    String firstAnn = compiledTemplate.get().make(ann).toString();
    String firstBob = compiledTemplate.get().make(bob).toString();
    String secondAnn = compiledTemplate.get().make(ann).toString();

    assertEquals("Hello Ann", firstAnn);
    assertEquals("Hello Bob (guest)", firstBob);
    assertEquals(fresh(GREETING, ann), firstAnn);
    assertEquals(fresh(GREETING, bob), firstBob);
    assertEquals(firstAnn, secondAnn);
  }

  /**
   * The shipped push templates assign variables their context does not declare
   * (<code>eventTitle = _ctx.escapeHTML(eventTitle)</code>), and the context a
   * notification renders with is a mutable map (<code>TemplateContext</code>
   * extends <code>HashMap</code>). Kept for the following notifications, the
   * template resolves such an assignment in the rendering's own binding, so a
   * variable one notification assigns on one branch is not read by the next
   * one, which takes the other branch.
   *
   * @throws Exception when the template cannot be compiled or rendered
   */
  @Test
  void aVariableOneRenderingAssignsIsNotSeenByTheNext() throws Exception {
    String template = "<% if (guest) { tag = ' (guest)' } %>Hello ${name}<% try { out << tag } catch (MissingPropertyException e) { } %>";
    CompiledTemplate compiledTemplate = compiledTemplate(new CountingLoader(template));

    String guest = compiledTemplate.get().make(new HashMap<>(Map.of("name", "Bob", "guest", true))).toString();
    String member = compiledTemplate.get().make(new HashMap<>(Map.of("name", "Ann", "guest", false))).toString();

    assertEquals("Hello Bob (guest)", guest);
    assertEquals("Hello Ann", member);
    assertEquals(fresh(template, new HashMap<>(Map.of("name", "Ann", "guest", false))), member);
  }

  @Test
  void anUnreadableTemplateIsNotKeptAndIsReadAgainAtTheNextCall() {
    // TemplateUtils.loadGroovyTemplate answers an empty string when the
    // template cannot be read
    CountingLoader loader = new CountingLoader("", GREETING);
    CompiledTemplate compiledTemplate = compiledTemplate(loader);

    Template fallback = compiledTemplate.get();
    assertNotNull(fallback);
    assertEquals("", fallback.make(Map.of("name", "Ann", "guest", false)).toString());
    assertEquals(1, loader.reads.get());

    Template retried = compiledTemplate.get();
    assertNotSame(fallback, retried);
    assertEquals("Hello Ann", retried.make(Map.of("name", "Ann", "guest", false)).toString());
    assertEquals(2, loader.reads.get());

    assertSame(retried, compiledTemplate.get());
    assertEquals(2, loader.reads.get());
  }

  @Test
  void aBlankTemplateIsNotKeptAndIsReadAgainAtTheNextCall() {
    CountingLoader loader = new CountingLoader(" \n\t ", " \n\t ", GREETING);
    CompiledTemplate compiledTemplate = compiledTemplate(loader);

    Template firstFallback = compiledTemplate.get();
    Template secondFallback = compiledTemplate.get();

    assertEquals("", firstFallback.make(Map.of("name", "Ann", "guest", false)).toString());
    assertEquals("", secondFallback.make(Map.of("name", "Ann", "guest", false)).toString());
    assertEquals(2, loader.reads.get());

    Template template = compiledTemplate.get();
    assertEquals("Hello Ann", template.make(Map.of("name", "Ann", "guest", false)).toString());
    assertSame(template, compiledTemplate.get());
    assertEquals(3, loader.reads.get());
  }

  @Test
  void aLoaderThatThrowsGivesAnEmptyTemplateAndIsAskedAgainAtTheNextCall() {
    AtomicInteger reads = new AtomicInteger();
    CompiledTemplate compiledTemplate = new CompiledTemplate(provider(), KEY, path -> {
      if (reads.incrementAndGet() == 1) {
        throw new IllegalStateException("the template store is down");
      }
      return GREETING;
    });

    Template fallback = compiledTemplate.get();
    assertNotNull(fallback);
    assertEquals("", fallback.make(Map.of()).toString());

    Template template = compiledTemplate.get();
    assertEquals("Hello Ann", template.make(Map.of("name", "Ann", "guest", false)).toString());
    assertSame(template, compiledTemplate.get());
    assertEquals(2, reads.get());
  }

  @Test
  void aTemplateThatDoesNotCompileIsNotKeptAndIsReadAgainAtTheNextCall() {
    // an unclosed scriptlet is refused by the Groovy engine itself
    CountingLoader loader = new CountingLoader("Hello <% if (", GREETING);
    CompiledTemplate compiledTemplate = compiledTemplate(loader);

    Template fallback = compiledTemplate.get();
    assertNotNull(fallback);
    assertEquals("", fallback.make(Map.of()).toString());

    Template template = compiledTemplate.get();
    assertEquals("Hello Ann", template.make(Map.of("name", "Ann", "guest", false)).toString());
    assertSame(template, compiledTemplate.get());
    assertEquals(2, loader.reads.get());
  }

  @Test
  void concurrentFirstCallsKeepOneTemplate() throws Exception {
    int callers = 16;
    // the read does not answer before every caller has started, so that they
    // all find the template missing
    CountDownLatch started = new CountDownLatch(callers);
    CountingLoader loader = new CountingLoader(GREETING).holdReadsUntil(started);
    CompiledTemplate compiledTemplate = compiledTemplate(loader);
    ExecutorService executor = Executors.newFixedThreadPool(callers);
    try {
      List<Future<Template>> results = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        results.add(executor.submit(() -> {
          started.countDown();
          return compiledTemplate.get();
        }));
      }

      Set<Template> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
      for (Future<Template> result : results) {
        distinct.add(result.get(30, TimeUnit.SECONDS));
      }

      assertEquals(1, distinct.size());
      assertEquals(1, loader.reads.get());
      assertTrue(distinct.iterator().next().make(Map.of("name", "Ann", "guest", false)).toString().startsWith("Hello Ann"));
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void aSharedTemplateIsRenderedByConcurrentNotificationsWithTheirOwnContext() throws Exception {
    int callers = 16;
    // each notification assigns a variable of its own into its mutable context
    CompiledTemplate compiledTemplate = compiledTemplate(new CountingLoader("<% who = name.toUpperCase() %>Hello ${who}"));
    ExecutorService executor = Executors.newFixedThreadPool(callers);
    try {
      List<Future<String>> results = new ArrayList<>();
      for (int i = 0; i < callers * 20; i++) {
        String name = "user" + i;
        results.add(executor.submit(() -> compiledTemplate.get().make(new HashMap<>(Map.of("name", name))).toString()));
      }
      for (int i = 0; i < results.size(); i++) {
        assertEquals("Hello USER" + i, results.get(i).get(30, TimeUnit.SECONDS));
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void eachInstanceKeepsItsOwnTemplate() {
    CompiledTemplate invitation = compiledTemplate(new CountingLoader("Invitation for ${name}"));
    CompiledTemplate reminder = compiledTemplate(new CountingLoader("Reminder for ${name}"));

    assertEquals("Reminder for Ann", reminder.get().make(Map.of("name", "Ann")).toString());
    assertEquals("Invitation for Ann", invitation.get().make(Map.of("name", "Ann")).toString());
    assertNotSame(invitation.get(), reminder.get());
  }

  private static CompiledTemplate compiledTemplate(UnaryOperator<String> loader) {
    return new CompiledTemplate(provider(), KEY, loader);
  }

  private static TemplateProvider provider() {
    TemplateProvider provider = mock(TemplateProvider.class);
    when(provider.getTemplateFilePathConfigs()).thenReturn(Map.of(KEY, TEMPLATE_PATH));
    return provider;
  }

  private static String fresh(String template, Map<String, Object> binding) throws Exception {
    return new GStringTemplateEngine().createTemplate(template).make(binding).toString();
  }

  /**
   * Answers the given contents one read after the other, the last one for every
   * following read, and counts the reads.
   */
  private static class CountingLoader implements UnaryOperator<String> {

    private final AtomicInteger reads = new AtomicInteger();

    private final List<String>  paths = Collections.synchronizedList(new ArrayList<>());

    private final String[]      contents;

    private CountDownLatch      gate;

    CountingLoader(String... contents) {
      this.contents = contents;
    }

    /**
     * Makes each read wait, bounded, for the latch to open before it answers.
     */
    CountingLoader holdReadsUntil(CountDownLatch latch) {
      this.gate = latch;
      return this;
    }

    @Override
    public String apply(String path) {
      int read = reads.getAndIncrement();
      paths.add(path);
      if (gate != null) {
        awaitGate();
      }
      return contents[Math.min(read, contents.length - 1)];
    }

    private void awaitGate() {
      try {
        if (!gate.await(30, TimeUnit.SECONDS)) {
          throw new IllegalStateException("the callers did not all start");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
  }

}
