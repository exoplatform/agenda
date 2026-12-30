package org.exoplatform.agenda.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.AvailabilitySharing;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.EventReminderParameter;
import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ObjectParameter;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

public class AgendaUserSettingsServiceImpl implements AgendaUserSettingsService {

  private static final String          AGENDA_USER_SETTINGS_PARAM_KEY = "agenda.user.settings";

  public static final Scope            AGENDA_USER_SETTING_SCOPE      = Scope.APPLICATION.id("Agenda");

  public static final String           AGENDA_USER_SETTING_KEY        = "AgendaSettings";

  private static final String          EMBED_MAP_PROVIDER_KEY         = "embedMapProvider";

  /**
   * The key the per-user availability sharing choice is stored under. Its own
   * key, beside the settings blob rather than inside it — see
   * {@link AgendaUserSettingsService#saveAvailabilitySharing}.
   */
  private static final String          SHARE_AVAILABILITY_KEY         = "shareAvailability";

  private static final Log             LOG                            =
                                           ExoLogger.getLogger(AgendaUserSettingsServiceImpl.class);

  private AgendaEventConferenceService agendaEventConferenceService;

  private AgendaRemoteEventService     agendaRemoteEventService;

  private SettingService               settingService;

  private AgendaUserSettings           defaultUserSettings            = null;

  private List<EventReminderParameter> defaultReminders               = new ArrayList<>();

  public AgendaUserSettingsServiceImpl(AgendaEventConferenceService agendaEventConferenceService,
                                       AgendaRemoteEventService agendaRemoteEventService,
                                       SettingService settingService,
                                       InitParams initParams) {
    this.agendaEventConferenceService = agendaEventConferenceService;
    this.agendaRemoteEventService = agendaRemoteEventService;
    this.settingService = settingService;

    Iterator<ObjectParameter> objectParamIterator = initParams.getObjectParamIterator();
    if (objectParamIterator != null) {
      while (objectParamIterator.hasNext()) {
        ObjectParameter objectParameter = objectParamIterator.next();
        Object objectParam = objectParameter.getObject();
        if (objectParam instanceof EventReminderParameter) {
          EventReminderParameter eventReminderParameter = (EventReminderParameter) objectParam;
          defaultReminders.add(eventReminderParameter);
        }
      }
    }

    if (initParams.containsKey(AGENDA_USER_SETTINGS_PARAM_KEY)) {
      defaultUserSettings = (AgendaUserSettings) initParams.getObjectParam(AGENDA_USER_SETTINGS_PARAM_KEY).getObject();
    }
    if (defaultUserSettings == null) {
      defaultUserSettings = new AgendaUserSettings();
    }
  }

  @Override
  public void saveAgendaUserSettings(long userIdentityId, AgendaUserSettings agendaUserSettings) {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("User identity id is mandatory");
    }
    if (agendaUserSettings == null) {
      throw new IllegalArgumentException("Agenda settings are empty");
    }

    this.settingService.set(Context.USER.id(String.valueOf(userIdentityId)),
                            AGENDA_USER_SETTING_SCOPE,
                            AGENDA_USER_SETTING_KEY,
                            SettingValue.create(toStoredValue(agendaUserSettings)));
  }

  @Override
  public AgendaUserSettings getAgendaUserSettings(long userIdentityId) {
    SettingValue<?> settingValue = this.settingService.get(Context.USER.id(String.valueOf(userIdentityId)),
                                                           AGENDA_USER_SETTING_SCOPE,
                                                           AGENDA_USER_SETTING_KEY);
    List<RemoteProvider> remoteProviders = agendaRemoteEventService.getRemoteProviders()
                                                                   .stream()
                                                                   .map(RemoteProvider::withoutSecretKey)
                                                                   .toList();
    AgendaUserSettings agendaUserSettings = null;
    if (settingValue == null || settingValue.getValue() == null || StringUtils.isBlank(settingValue.getValue().toString())) {
      agendaUserSettings = defaultUserSettings.clone();
      agendaUserSettings.setReminders(getDefaultReminders());
      agendaUserSettings.setRemoteProviders(remoteProviders);
    } else {
      agendaUserSettings = AgendaUserSettings.fromString(settingValue.getValue().toString());
      agendaUserSettings.setRemoteProviders(remoteProviders);
    }

    return agendaUserSettings;
  }

  /**
   * {@inheritDoc} The account is upserted into the user's connected-accounts
   * list rather than overwriting a single pair of fields, so connecting a
   * second provider (e.g. Google beside CalDAV) no longer evicts the first.
   */
  @Override
  public void saveUserConnector(String connectorName, String connectorUserId, long userIdentityId) {
    if (StringUtils.isBlank(connectorName)) {
      throw new IllegalArgumentException("connectorName parameter is mandatory");
    }
    if (StringUtils.isBlank(connectorUserId)) {
      throw new IllegalArgumentException("connectorUserId parameter is mandatory");
    }
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId parameter is mandatory");
    }

    AgendaUserSettings agendaUserSettings = getAgendaUserSettings(userIdentityId);

    List<RemoteProvider> remoteProviders = agendaUserSettings.getRemoteProviders();
    boolean enabledRemoteProvider = remoteProviders.stream()
                                                   .anyMatch(remoteProvider -> StringUtils.equals(remoteProvider.getName(),
                                                                                                  connectorName)
                                                       && remoteProvider.isEnabled());

    if (!enabledRemoteProvider) {
      throw new IllegalStateException("Connector " + connectorName + " is not enabled");
    }

    agendaUserSettings.addOrUpdateConnectedConnector(connectorName, connectorUserId);
    saveAgendaUserSettings(userIdentityId, agendaUserSettings);
  }

  /**
   * {@inheritDoc} Removes only the given provider's account: disconnecting a
   * Google account must not take the CalDAV account backing "My Calendars"
   * with it, and vice versa.
   */
  @Override
  public void removeUserConnector(String connectorName, long userIdentityId) {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId parameter is mandatory");
    }
    AgendaUserSettings agendaUserSettings = getAgendaUserSettings(userIdentityId);
    agendaUserSettings.removeConnectedConnector(connectorName);
    saveAgendaUserSettings(userIdentityId, agendaUserSettings);
  }

  /**
   * The stored settings don't hold the list of connectors: it is the platform's,
   * added at each read.
   */
  private String toStoredValue(AgendaUserSettings agendaUserSettings) {
    List<RemoteProvider> remoteProviders = agendaUserSettings.getRemoteProviders();
    agendaUserSettings.setRemoteProviders(null);
    try {
      return agendaUserSettings.toString();
    } finally {
      agendaUserSettings.setRemoteProviders(remoteProviders);
    }
  }

  @Override
  public List<EventReminderParameter> getDefaultReminders() {
    return Collections.unmodifiableList(defaultReminders);
  }

  @Override
  public String getEmbedMapProvider() {
    SettingValue<?> settingValue = this.settingService.get(Context.GLOBAL,
                                                           AGENDA_USER_SETTING_SCOPE,
                                                           EMBED_MAP_PROVIDER_KEY);
    return settingValue != null && settingValue.getValue() != null
        ? settingValue.getValue().toString()
        : null;
  }

  @Override
  public void saveEmbedMapProvider(String providerId) {
    if (StringUtils.isBlank(providerId)) {
      throw new IllegalArgumentException("providerId is mandatory");
    }
    this.settingService.set(Context.GLOBAL,
                            AGENDA_USER_SETTING_SCOPE,
                            EMBED_MAP_PROVIDER_KEY,
                            SettingValue.create(providerId));
  }

  @Override
  public void removeEmbedMapProvider() {
    this.settingService.remove(Context.GLOBAL,
                               AGENDA_USER_SETTING_SCOPE,
                               EMBED_MAP_PROVIDER_KEY);
  }

  /**
   * {@inheritDoc} Stored under its own key in the user's settings context, in
   * the same scope as the settings blob but beside it, so that a settings save
   * that does not know about this field cannot silently reset it.
   */
  @Override
  public AvailabilitySharing getAvailabilitySharing(long userIdentityId) {
    SettingValue<?> settingValue = this.settingService.get(Context.USER.id(String.valueOf(userIdentityId)),
                                                           AGENDA_USER_SETTING_SCOPE,
                                                           SHARE_AVAILABILITY_KEY);
    String storedValue = settingValue == null || settingValue.getValue() == null ? null : settingValue.getValue().toString();
    if (StringUtils.isBlank(storedValue)) {
      return AvailabilitySharing.DEFAULT;
    }
    return AvailabilitySharing.parse(storedValue).orElseGet(() -> {
      LOG.warn("Unknown availability sharing value '{}' stored for identity {}; it is read as '{}'",
               storedValue,
               userIdentityId,
               AvailabilitySharing.NOBODY.getValue());
      return AvailabilitySharing.NOBODY;
    });
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void saveAvailabilitySharing(long userIdentityId, AvailabilitySharing availabilitySharing) {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("agenda.availability.userIdentityMandatory");
    }
    if (availabilitySharing == null) {
      throw new IllegalArgumentException("agenda.availability.sharingMandatory");
    }
    this.settingService.set(Context.USER.id(String.valueOf(userIdentityId)),
                            AGENDA_USER_SETTING_SCOPE,
                            SHARE_AVAILABILITY_KEY,
                            SettingValue.create(availabilitySharing.getValue()));
  }

}
