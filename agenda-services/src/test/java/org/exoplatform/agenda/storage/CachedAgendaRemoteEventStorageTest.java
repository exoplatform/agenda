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
package org.exoplatform.agenda.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Before;
import org.junit.Test;

import org.exoplatform.agenda.dao.RemoteEventDAO;
import org.exoplatform.agenda.dao.RemoteProviderDAO;
import org.exoplatform.agenda.entity.RemoteProviderEntity;
import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.agenda.storage.cached.CachedAgendaRemoteEventStorage;
import org.exoplatform.services.cache.CacheService;
import org.exoplatform.services.cache.concurrent.ConcurrentFIFOExoCache;

/**
 * The cache of the remote providers' list, against a real cache.
 */
public class CachedAgendaRemoteEventStorageTest {

  private RemoteProviderDAO              remoteProviderDAO;

  private CachedAgendaRemoteEventStorage storage;

  @Before
  public void setUp() {
    CacheService cacheService = mock(CacheService.class);
    when(cacheService.getCacheInstance(CachedAgendaRemoteEventStorage.REMOTE_PROVIDERS_CACHE_NAME)).thenReturn(new ConcurrentFIFOExoCache<>(CachedAgendaRemoteEventStorage.REMOTE_PROVIDERS_CACHE_NAME,
                                                                                                                                           10));
    remoteProviderDAO = mock(RemoteProviderDAO.class);
    when(remoteProviderDAO.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
    storage = new CachedAgendaRemoteEventStorage(cacheService, remoteProviderDAO, mock(RemoteEventDAO.class));
  }

  @Test
  public void testEmptyListIsKept() {
    when(remoteProviderDAO.findAll()).thenReturn(Collections.emptyList());

    assertTrue(storage.getRemoteProviders().isEmpty());
    assertTrue(storage.getRemoteProviders().isEmpty());

    verify(remoteProviderDAO, times(1)).findAll();
  }

  @Test
  public void testEveryReadGetsItsOwnCopies() {
    when(remoteProviderDAO.findAll()).thenReturn(List.of(entity("key")));

    List<RemoteProvider> changedByTheCaller = storage.getRemoteProviders();
    changedByTheCaller.get(0).setApiKey("changed");
    changedByTheCaller.add(new RemoteProvider());

    List<RemoteProvider> read = storage.getRemoteProviders();
    assertEquals(1, read.size());
    assertEquals("key", read.get(0).getApiKey());
    assertNotSame(read.get(0), storage.getRemoteProviders().get(0));
    verify(remoteProviderDAO, times(1)).findAll();
  }

  @Test
  public void testCopyKeepsEveryField() {
    RemoteProvider provider = new RemoteProvider(1, "connector", "key", "secret", true, true);
    RemoteProvider copy = provider.clone();
    assertNotSame(provider, copy);
    assertEquals(provider, copy);

    // A copy without the secret still says that one is stored
    RemoteProvider copyWithoutSecret = provider.withoutSecretKey().clone();
    assertNull(copyWithoutSecret.getSecretKey());
    assertTrue(copyWithoutSecret.isSecretKeyStored());
    assertEquals(provider.withoutSecretKey(), copyWithoutSecret);
  }

  @Test
  public void testSaveEvictsTheList() {
    when(remoteProviderDAO.findAll()).thenReturn(List.of(entity("key")), List.of(entity("new key")));
    assertEquals("key", storage.getRemoteProviders().get(0).getApiKey());

    storage.saveRemoteProvider(new RemoteProvider(1, "connector", "new key", null, true, null));

    assertEquals("new key", storage.getRemoteProviders().get(0).getApiKey());
    verify(remoteProviderDAO, times(2)).findAll();
  }

  @Test
  public void testLoadCrossingASaveIsNotKept() {
    AtomicBoolean saved = new AtomicBoolean();
    when(remoteProviderDAO.findAll()).thenAnswer(invocation -> {
      if (saved.compareAndSet(false, true)) {
        // A save ends while this load still holds what it read before it
        storage.saveRemoteProvider(new RemoteProvider(1, "connector", "new key", null, true, null));
        return List.of(entity("key"));
      }
      return List.of(entity("new key"));
    });

    assertEquals("key", storage.getRemoteProviders().get(0).getApiKey());

    assertEquals("new key", storage.getRemoteProviders().get(0).getApiKey());
  }

  private RemoteProviderEntity entity(String apiKey) {
    RemoteProviderEntity entity = new RemoteProviderEntity();
    entity.setId(1L);
    entity.setName("connector");
    entity.setApiKey(apiKey);
    entity.setEnabled(true);
    return entity;
  }

}
