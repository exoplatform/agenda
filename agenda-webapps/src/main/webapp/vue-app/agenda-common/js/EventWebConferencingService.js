import {toDate} from './AgendaUtils.js';

export function checkWebConferencingEnabled() {
  return loadWebContferencing();
}

export function getAllProviders(spaceIdentityId) {
  return checkWebConferencingEnabled()
    .then(enabled => enabled && global.webConferencing.getAllProviders(spaceIdentityId,true) || null);
}

// the lookup of a call never settles when no connector registered its provider on the page
const CALL_TIMEOUT = 5000;

export function deleteEventWebConferencing(event,conference) {
  const providerType = conference && conference.type;
  // a conference saved as a link names no provider to look its call up with, and that lookup would never answer
  if (!providerType || providerType === 'manual' || !global.webConferencing || !global.webConferencing.deleteCall || !conference.url) {
    return Promise.resolve(null);
  }
  let timer;
  const timeout = new Promise((resolve, reject) => {
    timer = window.setTimeout(() => reject(new Error(`The call of ${conference.url} was not deleted in time`)), CALL_TIMEOUT);
  });
  return Promise.race([Promise.resolve(deleteConference(event, conference)), timeout])
    .finally(() => window.clearTimeout(timer));
}

export function saveEventWebConferencing(event, conference) {
  console.debug('Saving event web conferencing', event, conference);

  const providerType = conference && conference.type;
  if (!providerType) {
    return Promise.resolve(null);
  } else if (providerType === 'manual') {
    return Promise.resolve(conference);
  } else if (!global.webConferencing) {
    return Promise.resolve(null);
  }
  if (conference.url) {
    if (global.webConferencing.updateCall) {
      // Update existing conference
      return updateConference(event, conference);
    } else {
      return Promise.resolve(null);
    }
  } else {
    if (global.webConferencing.addCall) {
      // Create new conference
      return createConference(event, conference);
    } else {
      return Promise.resolve(null);
    }
  }
}

function deleteConference(event, conference) {
  return global.webConferencing.findCallId(conference.url, conference.type)
    .then(callId => {
      if (!callId) {
        // The call is already deleted or inexistant
        return;
      }
      return global.webConferencing.deleteCall(callId, conference.type, event.id || null);
    });
}

function createConference(event, conference) {
  // FIXME : Web conferencing uses userName for users and Space Identity id for spaces
  return getAllIdentities(event.attendees)
    .then(identities => {
      const participants = identities.filter(identity => identity && identity.providerId === 'organization' && identity?.profile?.dataEntity?.enabled).map(identity => identity.remoteId);
      const spaces = identities.filter(identity => identity && identity.providerId === 'space').map(identity => identity.remoteId);
      const {startDate, endDate, allDay} = getConferenceSchedule(event);
      return global.webConferencing.addCall({
        title: event.summary,
        owner: event.calendar.owner.id,
        ownerType: 'space_event',
        // the call of a saved event is set up by whoever may edit that event; a date of a series not saved on its own has
        // id 0, and its call is the series' one
        eventId: event.id || event.parent && event.parent.id || null,
        provider: conference.type,
        participants: participants && participants.join(';') || null,
        spaces: spaces && spaces.join(';') || null,
        group: true,
        startDate,
        endDate,
        recurrence: event.recurrence,
        allDay,
      });
    })
    .then(callDetails => {
      conference.url = callDetails.inviteId ? `${callDetails.url}?inviteId=${callDetails.inviteId}` : callDetails.url;
      return conference;
    });
}

function updateConference(event, conference) {
  const lookup = Promise.resolve(global.webConferencing.findCallId(conference.url, conference.type));
  let timer;
  const expiry = new Promise(resolve => timer = window.setTimeout(() => resolve(true), CALL_TIMEOUT));
  return Promise.race([lookup.then(() => false, () => false), expiry])
    .then(expired => {
      window.clearTimeout(timer);
      if (expired) {
        // the conference is saved as it is: a later answer changes nothing, and no call is created instead
        // eslint-disable-next-line no-console
        console.warn(`The call of ${conference.url} was not found in time, it is kept as it is`);
        return conference;
      }
      return updateFoundConference(event, conference, lookup);
    });
}

function updateFoundConference(event, conference, lookup) {
  let callId = null;
  return lookup
    .then(data => {
      if (!data) {
        throw new Error(`Conference with url ${conference.url} doesn't exist. Creating new one.`);
      }
      callId = data;
      return getAllIdentities(event.attendees);
    })
    .then(identities => {
      // FIXME : Web conferencing uses userName for users and Space Identity id for spaces
      const participants = identities.filter(identity => identity && identity.providerId === 'organization').map(identity => identity.remoteId);
      const spaces = identities.filter(identity => identity && identity.providerId === 'space').map(identity => identity.remoteId);
      const {startDate, endDate, allDay} = getConferenceSchedule(event);
      return global.webConferencing.updateCall(callId, {
        title: event.summary,
        owner: event.calendar.owner.id,
        ownerType: 'space_event',
        // the call of a saved event is set up by whoever may edit that event; a date of a series not saved on its own has
        // id 0, and its call is the series' one
        eventId: event.id || event.parent && event.parent.id || null,
        provider: conference.type,
        participants: participants && participants.join(';') || null,
        spaces: spaces && spaces.join(';') || null,
        group: true,
        startDate,
        endDate,
        recurrence: event.recurrence,
        allDay,
      });
    })
    .then(callDetails => {
      conference.url = callDetails.inviteId ? `${callDetails.url}?inviteId=${callDetails.inviteId}` : conference.url;
      return conference;
    })
    .catch(() => createConference(event, conference));
}

/**
 * The schedule handed to the provider is the one the server saves. With a
 * single date option, the server takes the event's start, end and all-day
 * flag from that option (AgendaEventServiceImpl#checkAndComputeDateOptions),
 * and the full event form edits the option, not the event's own allDay. An
 * all-day day comes back from the server without time ('2026-10-06'), which
 * new Date() reads as midnight UTC: toDate reads it as midnight in the
 * browser time zone, so that the provider gets the event day.
 *
 * @param {Object} event the event being saved
 * @returns {Object} the startDate, endDate and allDay given to the provider
 */
function getConferenceSchedule(event) {
  const schedule = event.dateOptions && event.dateOptions.length === 1 && event.dateOptions[0] || event;
  const allDay = !!schedule.allDay;
  const parseDate = allDay ? toDate : date => new Date(date);
  const start = schedule.start || schedule.startDate;
  const end = schedule.end || schedule.endDate;
  const startDate = parseDate(start);
  const endDate = end && parseDate(end) || event.recurrence && event.recurrence.until && new Date(event.recurrence.until) || null;
  return {startDate, endDate, allDay};
}

function getAllIdentities(attendees) {
  const promises = [];
  attendees.forEach(attendee => {
    promises.push(Vue.prototype.$identityService.getIdentityByProviderIdAndRemoteId(attendee.identity.providerId, attendee.identity.remoteId));
  });
  return Promise.all(promises);
}

function loadWebContferencing() {
  return new Promise(resolve => {
    // Load lazily webconferencing API
    if (window.require.defined('SHARED/webConferencing')) {
      window.require(['SHARED/webConferencing'], webConferencingAPI => {
        global.webConferencing = webConferencingAPI;
        return resolve(!!webConferencingAPI);
      });
    }
    return resolve(!!global.webConferencing);
  });
}

loadWebContferencing();
