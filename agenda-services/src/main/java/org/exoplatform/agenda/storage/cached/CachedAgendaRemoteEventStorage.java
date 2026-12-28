/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
*/
package org.exoplatform.agenda.storage.cached;

import java.util.List;
import java.util.stream.Collectors;

import org.exoplatform.agenda.dao.RemoteEventDAO;
import org.exoplatform.agenda.dao.RemoteProviderDAO;
import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.agenda.storage.AgendaRemoteEventStorage;
import org.exoplatform.commons.cache.future.FutureExoCache;
import org.exoplatform.commons.cache.future.Loader;
import org.exoplatform.services.cache.CacheService;
import org.exoplatform.services.cache.ExoCache;

/**
 * Keeps the list of remote providers, the same for every user, in a cache. A
 * provider holds connection data: the other nodes of a cluster are sent
 * invalidations of the list, never its values, and every read gets copies, so
 * that what a caller changes stays its own.
 */
public class CachedAgendaRemoteEventStorage extends AgendaRemoteEventStorage {

  public static final String                                         REMOTE_PROVIDERS_CACHE_NAME = "agenda.remoteProvider";

  /** The only entry of the cache: the platform has one list of providers. */
  private static final String                                        REMOTE_PROVIDERS_KEY        = "all";

  private final FutureExoCache<String, List<RemoteProvider>, Object> remoteProvidersFutureCache;

  public CachedAgendaRemoteEventStorage(CacheService cacheService,
                                        RemoteProviderDAO remoteProviderDAO,
                                        RemoteEventDAO remoteEventDAO) {
    super(remoteProviderDAO, remoteEventDAO);
    ExoCache<String, List<RemoteProvider>> remoteProvidersCache = cacheService.getCacheInstance(REMOTE_PROVIDERS_CACHE_NAME);
    this.remoteProvidersFutureCache = new FutureExoCache<>(new Loader<String, List<RemoteProvider>, Object>() {
      @Override
      public List<RemoteProvider> retrieve(Object context, String key) {
        return CachedAgendaRemoteEventStorage.super.getRemoteProviders();
      }
    }, remoteProvidersCache);
  }

  @Override
  public List<RemoteProvider> getRemoteProviders() {
    return remoteProvidersFutureCache.get(null, REMOTE_PROVIDERS_KEY)
                                     .stream()
                                     .map(RemoteProvider::clone)
                                     .collect(Collectors.toList());
  }

  /**
   * Saves the provider, then evicts the list, and forgets a load still in flight
   * on this node, so that it cannot put back what it read before the change. The
   * cache's live time bounds one on another node.
   */
  @Override
  public RemoteProvider saveRemoteProvider(RemoteProvider remoteProvider) {
    RemoteProvider savedRemoteProvider = super.saveRemoteProvider(remoteProvider);
    remoteProvidersFutureCache.removeFuture(REMOTE_PROVIDERS_KEY);
    remoteProvidersFutureCache.remove(REMOTE_PROVIDERS_KEY);
    return savedRemoteProvider;
  }
}
