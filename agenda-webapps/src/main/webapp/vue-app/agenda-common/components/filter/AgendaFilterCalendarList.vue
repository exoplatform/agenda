<template>
  <v-list dense>
    <!-- full (drawer) header: select-all, search and selection type filter.
         In compact mode (left panel) no header line is displayed at all: the
         panel shows only one row per calendar under its section title, and
         the search lives in that title, handed down through the keyword prop -->
    <v-list-item v-if="!compact" class="agenda-calendar-settings px-0">
      <v-list-item-action class="me-2 ms-4">
        <v-checkbox
          v-model="selectAll"
          :indeterminate="partiallySelected"
          color="primary"
          class="agenda-calendar-settings-color ma-auto"
          @click="changeAllSelection" />
      </v-list-item-action>
      <v-list-item-content>
        <agenda-filter-calendar-search
          ref="queryInput"
          v-model="query"
          class="mb-0 mt-1" />
      </v-list-item-content>
      <v-list-item-action class="ms-2">
        <select
          v-model="selectionType"
          class="width-auto my-auto subtitle-1 ignore-vuetify-classes">
          <option value="all">{{ $t('agenda.all') }}</option>
          <option value="selected">{{ $t('agenda.selected') }}</option>
          <option value="nonSelected">{{ $t('agenda.nonSelected') }}</option>
        </select>
      </v-list-item-action>
    </v-list-item>
    <!-- compact (left panel) mode: honest states while the first retrieval is
         in flight or when it genuinely returned nothing -->
    <v-list-item v-if="compact && loading && !calendars.length" class="justify-center">
      <v-progress-circular
        indeterminate
        color="primary"
        size="24" />
    </v-list-item>
    <v-list-item v-else-if="compact && initialized && !loading && !calendars.length">
      <v-list-item-content class="text-subtitle text-truncate pl-9">
        {{ $t('agenda.leftPanel.noCalendars') }}
      </v-list-item-content>
    </v-list-item>
    <!-- Keyed on owner AND calendar: an owner is not a row identity. This
         list holds space calendars, and nothing stops a space owning more
         than one — two rows would then share a key, and Vue would reuse or
         drop one of them on re-render. The calendar id alone would not do
         either: a space with no calendar yet is served as an unsaved one,
         whose id is 0 for every such space. -->
    <agenda-filter-calendar-item
      v-for="calendar in filteredCalendars"
      :key="`${calendar.owner.id}-${calendar.id}`"
      :calendar="calendar"
      :owner-ids="spaceIdentityIds"
      :selected-owner-ids="value"
      @changeSelection="changeSelection" />

    <v-flex v-if="hasMore" class="agendaLoadMoreParent d-flex my-4 border-box-sizing">
      <v-btn
        :loading="loading"
        :disabled="loading"
        class="btn mx-auto"
        @click="loadMore">
        {{ $t('agenda.button.loadMore') }}
      </v-btn>
    </v-flex>
  </v-list>
</template>

<script>
export default {
  props: {
    value: {
      type: [Array, Boolean],
      default: () => [],
    },
    compact: {
      type: Boolean,
      default: false,
    },
    /**
     * A search keyword decided by the host, for the compact rendering whose
     * header — and therefore whose search field — belongs to the left panel.
     * The drawer keeps its own field bound to the query directly.
     */
    keyword: {
      type: String,
      default: null,
    },
  },
  data: () => ({
    spaces: [],
    calendars: [],
    selectionType: 'all',
    selectAll: true,
    loading: false,
    query: null,
    limit: 20,
    pageSize: 20,
    totalSize: 0,
    membershipSize: 0,
    initialized: false,
  }),
  computed: {
    /**
     * Calendars to display depending on the chosen selection type filter.
     *
     * @returns {Array} calendars to render
     */
    filteredCalendars() {
      if (this.selectionType === 'selected') {
        return this.selectedCalendars;
      } else if (this.selectionType === 'nonSelected') {
        return this.unselectedCalendars;
      }
      return this.calendars;
    },
    /**
     * Whether the 'select all' checkbox must display an indeterminate state:
     * some calendars are selected but not all of them.
     *
     * @returns {boolean} true when the selection is partial
     */
    partiallySelected() {
      return !!(Array.isArray(this.value) && this.value.length && (this.hasMore || this.spaceIdentityIds.length !== this.value.length));
    },
    /**
     * Whether more space calendars can be loaded from the server.
     *
     * @returns {boolean} true when a next page exists
     */
    hasMore() {
      return this.limit < this.totalSize;
    },
    /**
     * Identity ids of the loaded spaces, used as calendar owner ids.
     *
     * @returns {Array} space identity ids as numbers
     */
    spaceIdentityIds() {
      return this.toIdentityIds(this.spaces);
    },
    /**
     * Whether the selection is the 'all calendars' sentinel, the empty array
     * that also covers calendars not loaded yet.
     *
     * @returns {boolean} true when every calendar is selected by sentinel
     */
    allSelected() {
      return Array.isArray(this.value) && !this.value.length;
    },
    /**
     * Whether the loaded rows are only part of the user's spaces: a further
     * page exists, or a search keyword keeps the non-matching ones out.
     *
     * @returns {boolean} true when spaces exist beyond the loaded rows
     */
    partiallyLoaded() {
      return this.hasMore || !!this.query;
    },
    /**
     * Calendars currently selected: all of them when the selection is empty
     * (which means 'all'), none when the selection is false.
     *
     * @returns {Array} selected calendars
     */
    selectedCalendars() {
      if (this.value === false) {
        return [];
      }
      if (this.selectAll || !this.value || !this.value.length) {
        return this.calendars;
      }
      return this.calendars && this.calendars.filter(calendar => this.value.indexOf(Number(calendar.owner.id)) >= 0) || [];
    },
    /**
     * Calendars currently not selected.
     *
     * @returns {Array} unselected calendars
     */
    unselectedCalendars() {
      return this.calendars && this.calendars.filter(calendar => !this.selectedCalendars || !this.selectedCalendars.find(cal => cal.owner.id === calendar.owner.id)) || [];
    },
  },
  watch: {
    /**
     * Reloads the calendar list when the pagination limit grows.
     * @returns {void}
     */
    limit() {
      this.retrieveCalendars();
    },
    /**
     * Reloads the calendar list when the search query changes.
     * @returns {void}
     */
    query() {
      this.retrieveCalendars();
    },
    /**
     * Follows the keyword the host decided, through the same query the
     * drawer's own field drives, so both renderings search the same way.
     * @returns {void}
     */
    keyword() {
      this.query = this.keyword || null;
    },
    /**
     * Relays the loading state to the parent component.
     * @returns {void}
     */
    loading() {
      if (this.loading) {
        this.$emit('start-loading');
      } else {
        this.$emit('end-loading');
      }
    },
  },
  methods: {
    /**
     * Initializes the list state: loads the calendars when not loaded yet and
     * recomputes the 'select all' checkbox from the current selection value.
     *
     * @param {boolean} focus when true, focuses the search input (drawer
     *          usage); defaults to false to avoid stealing the focus when the
     *          list is displayed in the left panel
     * @returns {void}
     */
    reset(focus) {
      if (!this.calendars || !this.calendars.length) {
        this.retrieveCalendars();
      }
      this.selectAll = Array.isArray(this.value) && !this.value.length;
      if (focus) {
        window.setTimeout(() => {
          const input = this.$refs.queryInput && this.$refs.queryInput.$el.querySelector('input');
          if (input) {
            input.focus();
          }
        }, 200);
      }
    },
    /**
     * Loads the next page of space calendars.
     * @returns {void}
     */
    loadMore() {
      if (this.hasMore) {
        this.limit += this.pageSize;
      }
    },
    /**
     * Applies the 'select all' checkbox state to the whole selection.
     * @returns {void}
     */
    changeAllSelection() {
      if (this.selectAll) {
        this.checkAll();
      } else {
        this.uncheckAll();
      }
    },
    /**
     * Handles a single calendar (un)selection coming from a list item and
     * emits the new selection value, normalizing it to 'all' or 'none' when
     * the boundaries are reached.
     *
     * @param {Array|boolean} selectedOwnerIds new selection emitted by the
     *          item: an array of owner ids or false when nothing is selected
     * @returns {Promise|void} the pending narrowing when the selection has to
     *          be completed from the server, nothing otherwise
     */
    changeSelection(selectedOwnerIds) {
      if (selectedOwnerIds === false || !selectedOwnerIds.length) {
        this.uncheckAll();
      } else if (!this.query && !this.hasMore && selectedOwnerIds.length === this.spaceIdentityIds.length) {
        this.checkAll();
      } else if (this.allSelected && this.partiallyLoaded) {
        return this.narrowAllSelection(selectedOwnerIds);
      } else {
        this.selectAll = false;
        this.$emit('input', selectedOwnerIds);
      }
    },
    /**
     * Unselects one calendar out of 'all' when the loaded rows are not all
     * the rows.
     *
     * An item materializes 'all' from the rows it can see, so out of 'all'
     * it hands back the loaded ids minus its own. Behind a search keyword the
     * loaded rows are the matches only, and taking that list as the new
     * selection would drop every space the keyword kept out: unticking one
     * space of the two matching "project" would leave exactly the other one
     * displayed. A further page loses its spaces the same way. The list is
     * the one that knows the rows are partial, so it asks for the whole
     * membership once and excludes the unticked ids from that.
     *
     * @param {Array} selectedOwnerIds the loaded ids minus the unticked ones
     * @returns {Promise} resolved once the narrowed selection is emitted
     */
    narrowAllSelection(selectedOwnerIds) {
      const excludedOwnerIds = this.spaceIdentityIds.filter(id => selectedOwnerIds.indexOf(id) < 0);
      return this.retrieveMembershipIdentityIds().then(ownerIds => {
        const narrowedOwnerIds = ownerIds.filter(id => excludedOwnerIds.indexOf(id) < 0);
        this.selectAll = false;
        this.$emit('input', narrowedOwnerIds.length && narrowedOwnerIds || false);
      });
    },
    /**
     * Retrieves the identity ids of every space the user is member of, in
     * one page sized on the count the last unfiltered retrieval reported —
     * or, should none have reported one, on the current page size.
     *
     * @returns {Promise} resolved with the identity ids, as numbers
     */
    retrieveMembershipIdentityIds() {
      const limit = this.membershipSize || this.limit;
      return this.$spaceService.getSpaces(null, 0, limit, 'lastVisited', 'identity')
        .then(data => this.toIdentityIds(data && data.spaces));
    },
    /**
     * Maps spaces to their identity ids, which are the calendar owner ids.
     *
     * @param {Array} spaces spaces as the REST returns them
     * @returns {Array} identity ids as numbers
     */
    toIdentityIds(spaces) {
      return spaces && spaces.filter(space => space.identity && space.identity.id).map(space => Number(space.identity.id)) || [];
    },
    /**
     * Selects all calendars. Outside of a search, the canonical 'all selected'
     * value is an empty array so that newly loaded calendars are selected too.
     * @returns {void}
     */
    checkAll() {
      if (this.query) {
        this.selectAll = false;
        this.$emit('input', this.spaceIdentityIds.slice());
      } else {
        this.selectAll = true;
        this.$emit('input', []);
      }
    },
    /**
     * Unselects all calendars: the canonical 'none selected' value is false.
     * @returns {void}
     */
    uncheckAll() {
      this.selectAll = false;
      this.$emit('input', false);
    },
    /**
     * Retrieves the spaces the user is member of, then their calendars, and
     * refreshes the displayed list.
     *
     * The spaces are asked for in the platform's 'recent spaces' order — the
     * one the spaces sidebar shows — so that a user who belongs to dozens of
     * spaces meets the ones they work in on the first page instead of paging
     * through an alphabet. The order is decided server-side, before the page
     * is cut: sorting here would only reorder an already alphabetical page.
     *
     * It has to be the 'lastVisited' filter type and not 'member' sorted by
     * lastVisited: the latter is cached under the member key, which the
     * visit-time eviction does not touch, and would serve a stale order.
     *
     * @returns {Promise} resolved when the calendars are loaded
     */
    retrieveCalendars() {
      this.initialized = true;
      this.loading = true;
      return this.$spaceService.getSpaces(this.query, 0, this.limit, 'lastVisited', 'identity').then(data => {
        this.spaces = data && data.spaces || [];
        this.totalSize = data && data.size || 0;
        if (!this.query) {
          // the count of the whole membership, kept while a keyword narrows
          // totalSize down to its matches: it sizes the page asked for when a
          // selection has to be narrowed out of 'all'
          this.membershipSize = this.totalSize;
        }
        if (this.spaceIdentityIds.length) {
          return this.$calendarService.getCalendars(0, this.limit, false, this.spaceIdentityIds);
        }
      }).then(data => {
        this.calendars = this.sortByOwnerOrder(data && data.calendars || []);
      }).finally(() => this.loading = false);
    },
    /**
     * Puts a page of calendars back into the order their spaces were asked in.
     *
     * The calendars REST answers a set of owners, not a sequence: it returns
     * the saved calendars ordered by their own id and appends an unsaved one
     * per space that has none. Left as it comes, that discards the recency
     * order the spaces call established, so the whole point of asking for
     * recent spaces would be lost one call later.
     *
     * @param {Array} calendars calendars as returned by the server
     * @returns {Array} the same calendars, in the order of their owners
     */
    sortByOwnerOrder(calendars) {
      const rank = new Map(this.spaceIdentityIds.map((identityId, index) => [identityId, index]));
      return calendars.slice()
        .sort((first, second) => {
          const firstRank = rank.has(Number(first.owner && first.owner.id)) ? rank.get(Number(first.owner.id)) : Number.MAX_SAFE_INTEGER;
          const secondRank = rank.has(Number(second.owner && second.owner.id)) ? rank.get(Number(second.owner.id)) : Number.MAX_SAFE_INTEGER;
          return firstRank - secondRank;
        });
    },
  },
};
</script>
