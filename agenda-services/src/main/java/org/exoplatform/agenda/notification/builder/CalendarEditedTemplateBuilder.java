/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <gnu.org/licenses>.
 */
package org.exoplatform.agenda.notification.builder;

import static org.exoplatform.agenda.util.NotificationUtils.STORED_PARAMETER_CALENDAR_NAME;
import static org.exoplatform.agenda.util.NotificationUtils.STORED_PARAMETER_EVENT_URL;
import static org.exoplatform.agenda.util.NotificationUtils.buildTemplateCalendarEditedParameters;

import org.apache.commons.lang3.StringUtils;

import org.exoplatform.commons.api.notification.NotificationContext;
import org.exoplatform.commons.api.notification.channel.template.AbstractTemplateBuilder;
import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.model.MessageInfo;
import org.exoplatform.commons.api.notification.model.NotificationInfo;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.commons.api.notification.service.template.TemplateContext;
import org.exoplatform.commons.notification.template.TemplateUtils;
import org.exoplatform.container.ExoContainer;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import groovy.text.Template;

/**
 * Renders the "a colleague changed something in your calendar" notification
 * (EXO-90378), for the mail, on-site and push channels alike: everything the
 * template needs was stored on the notification when it was made, so nothing
 * is read again here — a deleted event has nothing left to read, and the three
 * kinds of change must read alike.
 */
public class CalendarEditedTemplateBuilder extends AbstractTemplateBuilder {

  private static final Log       LOG = ExoLogger.getLogger(CalendarEditedTemplateBuilder.class);

  private final TemplateProvider templateProvider;

  private final ExoContainer     container;

  private final boolean          pushNotification;

  private final CompiledTemplate compiledTemplate;

  /**
   * Builds the builder.
   *
   * @param templateProvider the channel's provider, holding the template path
   * @param container the portal container
   * @param key the plugin key
   * @param pushNotification whether the subject carries the link, as a push
   *          does
   */
  public CalendarEditedTemplateBuilder(TemplateProvider templateProvider,
                                       ExoContainer container,
                                       PluginKey key,
                                       boolean pushNotification) {
    this.templateProvider = templateProvider;
    this.container = container;
    this.pushNotification = pushNotification;
    this.compiledTemplate = new CompiledTemplate(templateProvider, key);
  }

  /**
   * Gives the Groovy template of this plugin, compiled by the first call that
   * can read it and shared by every notification this builder renders from
   * then on. Falls back to an empty template, not kept, rather than failing the
   * notification when it cannot be read.
   *
   * @return the compiled template, or null when even an empty one fails
   */
  @Override
  public Template getTemplateEngine() {
    return compiledTemplate.get();
  }

  /**
   * {@inheritDoc}
   */
  @Override
  protected MessageInfo makeMessage(NotificationContext ctx) {
    NotificationInfo notification = ctx.getNotificationInfo();
    RequestLifeCycle.begin(container);
    try {
      TemplateContext templateContext = buildTemplateCalendarEditedParameters(templateProvider, notification);
      MessageInfo messageInfo = new MessageInfo();
      String url = notification.getValueOwnerParameter(STORED_PARAMETER_EVENT_URL);
      if (pushNotification) {
        messageInfo.subject(url);
      } else {
        messageInfo.subject(TemplateUtils.processSubject(templateContext) + ":"
            + StringUtils.defaultString(notification.getValueOwnerParameter(STORED_PARAMETER_CALENDAR_NAME)));
      }
      messageInfo.body(TemplateUtils.processGroovy(templateContext));
      Throwable exception = templateContext.getException();
      if (exception != null) {
        LOG.warn("Error building notification content: {}", notification, exception);
      }
      ctx.setException(exception);
      return messageInfo.end();
    } catch (Throwable e) { // NOSONAR handle groovy exceptions of type java.lang.Error as well
      ctx.setException(e);
      LOG.warn("Error building notification content: {}", notification, e);
      return null;
    } finally {
      RequestLifeCycle.end();
    }
  }

}
