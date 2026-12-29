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

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import org.apache.commons.lang3.StringUtils;

import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.commons.notification.template.TemplateUtils;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import groovy.text.GStringTemplateEngine;
import groovy.text.Template;

/**
 * The Groovy template of one notification plugin on one channel, read and
 * compiled on the first call that finds it and kept from then on, so that the
 * notifications a builder renders share one compiled template instead of
 * compiling it again for each recipient.
 *
 * <p>
 * A template that cannot be read, is blank or does not compile is not kept: the
 * call that met it gets an empty template and a warning, as it always did, and
 * the next call reads the file again. Only the read and the compilation hold
 * the lock, and only until a template is kept: rendering happens outside, on
 * the {@link Template} returned, whose {@code make} gives each rendering its
 * own state.
 */
class CompiledTemplate {

  private static final Log                LOG  = ExoLogger.getLogger(CompiledTemplate.class);

  private final TemplateProvider          templateProvider;

  private final PluginKey                 key;

  private final UnaryOperator<String>     loader;

  private final Object                    lock     = new Object();

  private final AtomicReference<Template> compiled = new AtomicReference<>();

  /**
   * @param templateProvider the provider of the channel, holding the path of
   *          the template of each plugin
   * @param key the plugin whose template this is
   */
  CompiledTemplate(TemplateProvider templateProvider, PluginKey key) {
    this(templateProvider, key, TemplateUtils::loadGroovyTemplate);
  }

  CompiledTemplate(TemplateProvider templateProvider, PluginKey key, UnaryOperator<String> loader) {
    this.templateProvider = templateProvider;
    this.key = key;
    this.loader = loader;
  }

  /**
   * Gives the compiled template of the plugin, compiling it first when no call
   * has yet found it.
   *
   * @return the compiled template; an empty one, not kept, when the template
   *         cannot be read or compiled, or is blank; null when even an empty
   *         one cannot be compiled
   */
  Template get() {
    Template template = compiled.get();
    if (template != null) {
      return template;
    }
    synchronized (lock) {
      template = compiled.get();
      if (template != null) {
        return template;
      }
      return compileAndKeep();
    }
  }

  private Template compileAndKeep() {
    String templatePath = null;
    try {
      templatePath = templateProvider.getTemplateFilePathConfigs().get(key);
      String template = loader.apply(templatePath);
      if (StringUtils.isBlank(template)) {
        LOG.warn("Template not found {}", templatePath);
        return new GStringTemplateEngine().createTemplate("");
      }
      Template groovyTemplate = new GStringTemplateEngine().createTemplate(template);
      compiled.set(groovyTemplate);
      return groovyTemplate;
    } catch (Exception e) {
      LOG.warn("Error while compiling template {}", templatePath, e);
      try {
        return new GStringTemplateEngine().createTemplate("");
      } catch (Exception e1) {
        LOG.warn("Error while creating empty template", e1);
        return null;
      }
    }
  }

}
