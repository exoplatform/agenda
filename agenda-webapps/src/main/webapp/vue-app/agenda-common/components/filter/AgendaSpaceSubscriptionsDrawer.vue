<!--
 Copyright (C) 2026 eXo Platform SAS.

 This program is free software: you can redistribute it and/or modify
 it under the terms of the GNU Affero General Public License
 as published by the Free Software Foundation, either version 3 of the License, or
 (at your option) any later version.

 This program is distributed in the hope that it will be useful,
 but WITHOUT ANY WARRANTY; without even the implied warranty of
 MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License
 along with this program. If not, see <gnu.org/licenses>.
-->
<template>
  <!--
    The calendars a space subscribes to (EXO-90373), for its managers: add one by
    link, and for each who added it and when, when it was last refreshed, a
    warning when its last refresh failed, and Refresh now / Remove. Opened by a
    root event from the space calendar's menu in the personal agenda and from the
    space settings; mounted once on each page, never in a row. The server refuses
    anyone but a real manager of the space; the openers are only drawn for them.
  -->
  <exo-drawer
    ref="spaceSubscriptionsDrawer"
    :loading="loading"
    class="agendaSpaceSubscriptionsDrawer"
    right>
    <template slot="title">
      {{ $t('agenda.calendarSubscription.spaceDrawerTitle') }}
    </template>
    <template slot="content">
      <div class="d-flex flex-column fill-height border-box-sizing px-4 pt-4">
        <p class="text-body mb-4 agenda-space-subscriptions-explanation">
          {{ $t('agenda.calendarSubscription.spaceExplanation', {0: spaceName}) }}
        </p>
        <div
          v-if="loaded"
          :class="empty && 'align-center justify-center'"
          class="d-flex flex-column flex-grow-1">
          <p
            v-if="empty"
            class="text-subtitle mb-4 agenda-space-subscriptions-empty">
            {{ $t('agenda.calendarSubscription.spaceEmpty') }}
          </p>
          <v-btn
            :class="!empty && 'align-self-start mb-4'"
            class="btn btn-primary agenda-space-subscriptions-add"
            @click="add">
            <v-icon size="14" class="me-2">fas fa-plus</v-icon>
            {{ $t('agenda.calendarSubscription.add') }}
          </v-btn>
          <p
            v-if="loadError"
            class="error--text agenda-space-subscriptions-load-error"
            role="alert">
            {{ $t(loadError) }}
          </p>
          <v-list class="pa-0" dense>
            <v-list-item
              v-for="subscription in subscriptions"
              :key="subscription.id"
              class="px-0 agenda-space-subscription">
              <v-list-item-content class="py-2">
                <v-list-item-title :title="subscription.name" class="agenda-space-subscription-name">
                  <v-icon size="14" class="text-light-color me-2">fas fa-rss</v-icon>
                  {{ subscription.name }}
                </v-list-item-title>
                <v-list-item-subtitle class="agenda-space-subscription-added">
                  {{ addedLabel(subscription) }}
                </v-list-item-subtitle>
                <v-list-item-subtitle class="agenda-space-subscription-refreshed">
                  {{ refreshedLabel(subscription) }}
                </v-list-item-subtitle>
                <div
                  v-if="subscription.lastError"
                  class="warning--text text-wrap mt-1 agenda-space-subscription-warning"
                  role="alert">
                  <v-icon size="12" class="warning--text me-1">fas fa-exclamation-triangle</v-icon>
                  {{ warningLabel(subscription) }}
                </div>
              </v-list-item-content>
              <v-list-item-action class="align-self-start mt-1 mb-0 ms-2 agenda-calendar-actions">
                <v-menu
                  :value="isRowMenuOpen(subscription.id)"
                  content-class="agendaCalendarRowMenu"
                  offset-y
                  left
                  @input="toggleRowMenu(subscription.id, $event)">
                  <template #activator="{ on, attrs }">
                    <v-btn
                      v-bind="attrs"
                      :title="$t('agenda.calendar.actions')"
                      icon
                      small
                      v-on="on">
                      <v-icon size="16">fa-ellipsis-v</v-icon>
                    </v-btn>
                  </template>
                  <v-list dense class="pa-0">
                    <v-list-item
                      :disabled="refreshingIds.includes(subscription.id)"
                      class="agenda-space-subscription-refresh"
                      @click="refresh(subscription)">
                      <v-list-item-icon class="me-3 justify-center">
                        <v-icon size="16" class="icon-default-color">fas fa-sync-alt</v-icon>
                      </v-list-item-icon>
                      <v-list-item-title>{{ $t('agenda.calendarSubscription.refresh') }}</v-list-item-title>
                    </v-list-item>
                    <v-list-item class="agenda-space-subscription-remove" @click="confirmRemove(subscription)">
                      <v-list-item-icon class="me-3 justify-center">
                        <v-icon size="16" class="error-color">fas fa-unlink</v-icon>
                      </v-list-item-icon>
                      <v-list-item-title class="error--text">{{ $t('agenda.calendarSubscription.remove') }}</v-list-item-title>
                    </v-list-item>
                  </v-list>
                </v-menu>
              </v-list-item-action>
            </v-list-item>
          </v-list>
        </div>
      </div>
      <exo-confirm-dialog
        ref="removeConfirmDialog"
        :title="$t('agenda.calendarSubscription.removeConfirmTitle')"
        :message="removeMessage"
        :ok-label="$t('agenda.calendarSubscription.remove')"
        :cancel-label="$t('agenda.button.cancel')"
        @ok="remove" />
    </template>
  </exo-drawer>
</template>

<script>
import calendarRowMenuMixin from '../../js/CalendarRowMenuMixin.js';
import {WITHDRAWN_CODE, errorMessageKey} from '../../js/CalendarSubscriptionService.js';

export default {
  mixins: [calendarRowMenuMixin],
  data: () => ({
    ownerId: null,
    spaceName: '',
    subscriptions: [],
    loading: false,
    loaded: false,
    loadError: null,
    refreshingIds: [],
    toRemove: null,
  }),
  computed: {
    /**
     * @returns {Boolean} true once listed with nothing subscribed and no refusal:
     *          the empty state is then centred in the drawer's remaining height
     */
    empty() {
      return this.loaded && !this.subscriptions.length && !this.loadError;
    },
    /**
     * @returns {String} the confirmation sentence of a removal
     */
    removeMessage() {
      return this.toRemove && this.$t('agenda.calendarSubscription.removeConfirmMessage', {0: this.toRemove.name, 1: this.spaceName}) || '';
    },
  },
  created() {
    this.$root.$on('agenda-space-subscriptions-drawer-open', this.open);
    this.$root.$on('agenda-space-subscriptions-changed', this.changed);
  },
  beforeDestroy() {
    this.$root.$off('agenda-space-subscriptions-drawer-open', this.open);
    this.$root.$off('agenda-space-subscriptions-changed', this.changed);
  },
  methods: {
    /**
     * Opens the drawer on a space and lists its subscriptions.
     *
     * @param {Object} space {ownerId, spaceName}: the space's identity id and
     *          display name
     * @returns {Promise} resolved once listed
     */
    open(space) {
      this.ownerId = space && space.ownerId || null;
      this.spaceName = space && space.spaceName || '';
      this.subscriptions = [];
      this.loaded = false;
      this.loadError = null;
      this.toRemove = null;
      this.$refs.spaceSubscriptionsDrawer.open();
      return this.retrieve();
    },
    /**
     * Reads the space's subscriptions again, once a calendar was added to it.
     *
     * @param {Number} ownerId the space whose subscriptions changed
     * @returns {Promise} resolved once listed
     */
    changed(ownerId) {
      return ownerId && Number(ownerId) === Number(this.ownerId) ? this.retrieve() : Promise.resolve();
    },
    /**
     * Lists the space's subscriptions; a refusal is shown in place.
     *
     * @returns {Promise} resolved once listed
     */
    retrieve() {
      if (!this.ownerId) {
        return Promise.resolve();
      }
      this.loading = true;
      return this.$calendarSubscriptionService.getSubscriptions(this.ownerId)
        .then(subscriptions => {
          this.subscriptions = subscriptions || [];
          this.loadError = null;
        })
        .catch(error => {
          this.subscriptions = [];
          this.loadError = errorMessageKey(error && error.message);
        })
        .finally(() => {
          this.loading = false;
          this.loaded = true;
        });
    },
    /**
     * Opens the drawer adding a calendar link, for this space.
     *
     * @returns {void}
     */
    add() {
      this.$root.$emit('agenda-calendar-subscription-drawer-open', null, {ownerId: this.ownerId, spaceName: this.spaceName});
    },
    /**
     * A date as the user reads it.
     *
     * @param {Number} time epoch milliseconds
     * @param {Boolean} withTime whether the hour is given too
     * @returns {String} the date
     */
    formatDate(time, withTime) {
      const lang = window.eXo && eXo.env && eXo.env.portal && eXo.env.portal.language || 'en';
      const options = withTime
        ? {year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'}
        : {year: 'numeric', month: 'short', day: 'numeric'};
      return new Date(time).toLocaleString(lang, options);
    },
    /**
     * @param {Object} subscription a row
     * @returns {String} who added it and when
     */
    addedLabel(subscription) {
      return this.$t('agenda.calendarSubscription.addedBy', {
        0: subscription.creatorFullName || subscription.creatorUsername || '',
        1: subscription.createdDate ? this.formatDate(subscription.createdDate, false) : '',
      });
    },
    /**
     * @param {Object} subscription a row
     * @returns {String} when its feed was last imported, or that it never was
     */
    refreshedLabel(subscription) {
      return subscription.lastSuccessDate
        ? this.$t('agenda.calendarSubscription.lastRefresh', {0: this.formatDate(subscription.lastSuccessDate, true)})
        : this.$t('agenda.calendarSubscription.neverRefreshed');
    },
    /**
     * The warning of a subscription whose last refresh failed, in the words
     * of the one thing the two cases do not share: what becomes of the events
     * already imported (EXO-90402).
     *
     * Which failure, and whether anything was ever imported: the two questions
     * the row can answer at the moment it is drawn, and between them they pick
     * the sentence.
     *
     * `lastError` being {@link WITHDRAWN_CODE} is a link of this eXo that opens
     * nothing: only the in-process branch of the refresh raises it, from this
     * platform's own database, so it is eXo's own certain word that the
     * publisher withdrew the link — and it is the only failure on which the
     * imported events are removed, a week after the last refresh
     * (`AgendaCalendarSubscriptionServiceImpl#isWithdrawnForLong`). Any other
     * failure — an external ICS or webcal address that stopped answering, most
     * of them — is retried for ever and purges nothing, so the warning says
     * since when nothing has been imported and that the events stay as they
     * are.
     *
     * A withdrawn link that never imported anything is the third state, and it
     * is told apart because the cleanup does not reach it either: the purge is
     * guarded on the digest of a read that succeeded
     * (`refreshClaimed`, `getContentHash() != null`), which a subscription that
     * never imported does not carry, so nothing is ever removed from it and it
     * has nothing to remove. A cleanup is therefore never promised to it, and
     * the row says so directly under its own "Not refreshed yet".
     *
     * What is deliberately not claimed, in any of the three, is that the events
     * are on screen *now*. The purge runs once and the row then keeps its
     * failure for good — `forgetContent` clears the validators and the digest
     * and leaves the date, `recordFailure` re-arms the retry — so from a week
     * after the last refresh onwards a withdrawn link sits there, for ever,
     * with no events left. A sentence in the present tense would be false from
     * that hour on, and no field on the row can tell that hour from the one
     * before it. The rule is stated instead, which holds on both sides of it.
     *
     * The reason keeps its place at the head of the two sentences that carry
     * one: a manager who is to act on the warning needs to know what the link
     * answered, not only what happens to the events.
     *
     * Which date: the last successful refresh — the very one the row's own
     * "Last refresh" line shows, so the two never disagree. Successful, not
     * importing: a 304 and a body whose digest has not changed both record it
     * and import nothing, which is why the sentence it dates says nothing has
     * been *imported* since, and stays true either way.
     *
     * @param {Object} subscription a row
     * @returns {String} the warning
     */
    warningLabel(subscription) {
      if (subscription.lastError === WITHDRAWN_CODE) {
        return subscription.lastSuccessDate
          ? this.$t('agenda.calendarSubscription.withdrawn')
          : this.$t('agenda.calendarSubscription.withdrawnNeverImported');
      }
      const reason = this.$t(errorMessageKey(subscription.lastError));
      return subscription.lastSuccessDate
        ? this.$t('agenda.calendarSubscription.stillImported', {0: reason, 1: this.formatDate(subscription.lastSuccessDate, true)})
        : this.$t('agenda.calendarSubscription.neverImported', {0: reason});
    },
    /**
     * Refreshes a subscription now; the row takes the answer, a failure of the
     * link included, and the agenda reads the events again.
     *
     * @param {Object} subscription the row
     * @returns {Promise} resolved once shown
     */
    refresh(subscription) {
      if (this.refreshingIds.includes(subscription.id)) {
        return Promise.resolve();
      }
      this.refreshingIds = this.refreshingIds.concat(subscription.id);
      return this.$calendarSubscriptionService.refreshSubscription(subscription.id)
        .then(refreshed => {
          this.subscriptions = this.subscriptions.map(row => row.id === subscription.id && refreshed || row);
          if (refreshed && refreshed.lastError) {
            this.$root.$emit('alert-message', this.warningLabel(refreshed), 'warning');
          } else {
            this.$root.$emit('alert-message', this.$t('agenda.calendarSubscription.refreshed', {0: subscription.name}), 'success');
          }
          this.$root.$emit('agenda-refresh');
        })
        .catch(error => this.$root.$emit('alert-message', this.$t(errorMessageKey(error && error.message)), 'error'))
        .finally(() => this.refreshingIds = this.refreshingIds.filter(id => id !== subscription.id));
    },
    /**
     * Asks before removing.
     *
     * @param {Object} subscription the row
     * @returns {void}
     */
    confirmRemove(subscription) {
      this.toRemove = subscription;
      this.$refs.removeConfirmDialog.open();
    },
    /**
     * Removes the confirmed subscription from the space: its row goes and the
     * agenda reads the events again.
     *
     * @returns {Promise} resolved once done
     */
    remove() {
      const subscription = this.toRemove;
      if (!subscription) {
        return Promise.resolve();
      }
      return this.$calendarSubscriptionService.deleteSubscription(subscription.id)
        .then(() => {
          this.subscriptions = this.subscriptions.filter(row => row.id !== subscription.id);
          this.toRemove = null;
          this.$root.$emit('agenda-space-subscriptions-removed', this.ownerId);
          this.$root.$emit('alert-message', this.$t('agenda.calendarSubscription.removed', {0: subscription.name, 1: this.spaceName}), 'success');
          this.$root.$emit('agenda-refresh');
        })
        .catch(error => this.$root.$emit('alert-message', this.$t(errorMessageKey(error && error.message)), 'error'));
    },
  },
};
</script>
