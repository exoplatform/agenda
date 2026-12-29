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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.exoplatform.agenda.notification.provider.MailTemplateProvider;
import org.exoplatform.agenda.notification.provider.MobilePushTemplateProvider;
import org.exoplatform.agenda.notification.provider.WebTemplateProvider;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.commons.api.notification.channel.template.AbstractTemplateBuilder;
import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;

import groovy.text.GStringTemplateEngine;
import groovy.text.Template;

/**
 * The builders of the agenda notifications read and compile the template of
 * their plugin once, through the platform's own template reading, whatever the
 * number of notifications they render: what each builder gives is its own
 * template, as the Groovy engine compiles it, rendered for each notification
 * with that notification's context. The templates are served from files by the
 * class loader the platform's configuration manager reads <code>classpath:</code>
 * templates through, which counts the reads. The war templates the builders
 * read in production are not resolved by the test container.
 */
public class NotificationBuildersTemplateTest extends BaseAgendaEventTest {

  private static final String                    SERVED_FOLDER = "served-notification-templates/";

  private static final String                    TEMPLATE      =
                                                          "<% if (guest) { %>Guest<% } else { %>Member<% } %> of @name@: ${title}";

  private static final List<Map<String, Object>> CONTEXTS      = List.of(Map.of("guest", true, "title", "Standup"),
                                                                         Map.of("guest", false, "title", "Retro"));

  @Rule
  public TemporaryFolder                     folder        = new TemporaryFolder();

  private ClassLoader                        contextClassLoader;

  private ServedTemplates                    served;

  @Before
  public void serveTemplates() {
    contextClassLoader = Thread.currentThread().getContextClassLoader();
    served = new ServedTemplates(contextClassLoader);
    Thread.currentThread().setContextClassLoader(served);
  }

  @After
  public void restoreContextClassLoader() {
    Thread.currentThread().setContextClassLoader(contextClassLoader);
  }

  @Test
  public void testEveryBuilderReadsAndCompilesItsTemplateOnceOverSeveralNotifications() throws Exception {
    Set<Class<?>> builderClasses = new HashSet<>();
    for (TemplateProvider provider : providers()) {
      for (Map.Entry<PluginKey, AbstractTemplateBuilder> entry : provider.getTemplateBuilder().entrySet()) {
        AbstractTemplateBuilder builder = entry.getValue();
        String name = resourceName(provider, entry.getKey());
        String template = templateOf(name);
        serve(provider, entry.getKey(), name, template);

        Template first = builder.getTemplateEngine();
        Template second = builder.getTemplateEngine();

        assertNotNull(name, first);
        assertSame(name, first, second);
        for (Map<String, Object> context : CONTEXTS) {
          assertEquals(name, fresh(template, context), builder.getTemplateEngine().make(context).toString());
        }
        assertEquals(name, 1, served.reads(name));
        builderClasses.add(builder.getClass());
      }
    }
    assertTrue(builderClasses.toString(),
               builderClasses.containsAll(List.of(AgendaTemplateBuilder.class,
                                                  CalendarEditedTemplateBuilder.class,
                                                  CalendarSharedTemplateBuilder.class,
                                                  CapacityReachedTemplateBuilder.class,
                                                  DatePollNotificationBuilder.class,
                                                  ParticipationConfirmedTemplateBuilder.class,
                                                  ReminderTemplateBuilder.class,
                                                  ReplyTemplateBuilder.class,
                                                  VoteTemplateBuilder.class)));
  }

  @Test
  public void testAnUnreadableTemplateIsReadAgainAtTheNextCall() throws Exception {
    MailTemplateProvider provider = new MailTemplateProvider(container, channel("MAIL_CHANNEL"));
    AbstractTemplateBuilder builder = provider.getTemplateBuilder().get(NotificationUtils.EVENT_REMINDER_KEY);
    String name = resourceName(provider, NotificationUtils.EVENT_REMINDER_KEY);
    provider.getTemplateFilePathConfigs().put(NotificationUtils.EVENT_REMINDER_KEY, "classpath:/" + name);

    Template fallback = builder.getTemplateEngine();
    assertNotNull(fallback);
    assertEquals("", fallback.make(CONTEXTS.get(0)).toString());
    assertEquals(1, served.reads(name));

    String template = templateOf(name);
    serve(name, template);
    Template retried = builder.getTemplateEngine();
    assertNotSame(fallback, retried);
    assertEquals(fresh(template, CONTEXTS.get(0)), retried.make(CONTEXTS.get(0)).toString());
    assertEquals(2, served.reads(name));

    assertSame(retried, builder.getTemplateEngine());
    assertEquals(2, served.reads(name));
  }

  @Test
  public void testABlankTemplateIsReadAgainAtTheNextCall() throws Exception {
    WebTemplateProvider provider = new WebTemplateProvider(container, channel("WEB_CHANNEL"));
    AbstractTemplateBuilder builder = provider.getTemplateBuilder().get(NotificationUtils.EVENT_ADDED_KEY);
    String name = resourceName(provider, NotificationUtils.EVENT_ADDED_KEY);
    serve(provider, NotificationUtils.EVENT_ADDED_KEY, name, " \n\t ");

    assertEquals("", builder.getTemplateEngine().make(CONTEXTS.get(0)).toString());
    assertEquals("", builder.getTemplateEngine().make(CONTEXTS.get(0)).toString());
    assertEquals(2, served.reads(name));

    String template = templateOf(name);
    serve(name, template);
    Template retried = builder.getTemplateEngine();
    assertEquals(fresh(template, CONTEXTS.get(1)), retried.make(CONTEXTS.get(1)).toString());
    assertSame(retried, builder.getTemplateEngine());
    assertEquals(3, served.reads(name));
  }

  @Test
  public void testConcurrentFirstCallsKeepOneTemplate() throws Exception {
    int callers = 16;
    MobilePushTemplateProvider provider = new MobilePushTemplateProvider(container, channel("PUSH_CHANNEL"));
    AbstractTemplateBuilder builder = provider.getTemplateBuilder().get(NotificationUtils.EVENT_REPLY_KEY);
    String name = resourceName(provider, NotificationUtils.EVENT_REPLY_KEY);
    String template = templateOf(name);
    serve(provider, NotificationUtils.EVENT_REPLY_KEY, name, template);
    // the read does not answer before every caller has started, so that they
    // all find the template missing
    CountDownLatch started = new CountDownLatch(callers);
    served.holdReadsUntil(started);
    ExecutorService executor = Executors.newFixedThreadPool(callers);
    try {
      List<Future<Template>> results = new ArrayList<>();
      for (int i = 0; i < callers; i++) {
        results.add(executor.submit(() -> {
          started.countDown();
          return builder.getTemplateEngine();
        }));
      }

      Set<Template> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
      for (Future<Template> result : results) {
        distinct.add(result.get(30, TimeUnit.SECONDS));
      }

      assertEquals(1, distinct.size());
      assertEquals(1, served.reads(name));
      assertEquals(fresh(template, CONTEXTS.get(0)), distinct.iterator().next().make(CONTEXTS.get(0)).toString());
    } finally {
      executor.shutdownNow();
    }
  }

  private List<TemplateProvider> providers() {
    return List.of(new MailTemplateProvider(container, channel("MAIL_CHANNEL")),
                   new WebTemplateProvider(container, channel("WEB_CHANNEL")),
                   new MobilePushTemplateProvider(container, channel("PUSH_CHANNEL")));
  }

  private static String templateOf(String name) {
    return TEMPLATE.replace("@name@", name);
  }

  private static String resourceName(TemplateProvider provider, PluginKey key) {
    return SERVED_FOLDER + provider.getClass().getSimpleName() + "-" + key.getId() + ".gtmpl";
  }

  private void serve(TemplateProvider provider, PluginKey key, String name, String template) throws Exception {
    provider.getTemplateFilePathConfigs().put(key, "classpath:/" + name);
    serve(name, template);
  }

  private void serve(String name, String template) throws Exception {
    File file = new File(folder.getRoot(), name.replace('/', '_'));
    Files.writeString(file.toPath(), template, StandardCharsets.UTF_8);
    served.serve(name, file.toURI().toURL());
  }

  private static String fresh(String template, Map<String, Object> context) throws Exception {
    return new GStringTemplateEngine().createTemplate(template).make(context).toString();
  }

  private static InitParams channel(String channelId) {
    InitParams initParams = new InitParams();
    ValueParam value = new ValueParam();
    value.setName(TemplateProvider.CHANNEL_ID_KEY);
    value.setValue(channelId);
    initParams.addParam(value);
    return initParams;
  }

  /**
   * The class loader the configuration manager reads the classpath templates
   * through: it answers the files it was given, nothing for a template it was
   * not given, and counts each template's reads.
   */
  private static class ServedTemplates extends ClassLoader {

    private final Map<String, URL>           files   = new ConcurrentHashMap<>();

    private final Map<String, AtomicInteger> reads   = new ConcurrentHashMap<>();

    private CountDownLatch                   gate;

    ServedTemplates(ClassLoader parent) {
      super(parent);
    }

    void serve(String name, URL file) {
      files.put(name, file);
    }

    /**
     * Makes each read of a served template wait, bounded, for the latch to open
     * before it answers.
     */
    void holdReadsUntil(CountDownLatch latch) {
      this.gate = latch;
    }

    int reads(String name) {
      AtomicInteger count = reads.get(name);
      return count == null ? 0 : count.get();
    }

    @Override
    public URL getResource(String name) {
      if (!name.startsWith(SERVED_FOLDER)) {
        return super.getResource(name);
      }
      reads.computeIfAbsent(name, key -> new AtomicInteger()).incrementAndGet();
      awaitGate();
      return files.get(name);
    }

    private void awaitGate() {
      CountDownLatch latch = gate;
      if (latch == null) {
        return;
      }
      try {
        if (!latch.await(30, TimeUnit.SECONDS)) {
          throw new IllegalStateException("the callers did not all start");
        }
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    }
  }

}
