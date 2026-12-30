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
package org.exoplatform.agenda.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The drawer that opens an event over another page (EVA's chat) opens a date of
 * a repeated meeting too, given as « series@date » (EXO-98628).
 */
class ContentLinkDrawerTest {

  private static final Path EXTENSION = Path.of("../agenda-webapps/src/main/webapp/vue-app/content-link/extensions.js");

  private static final Path CHECK     = Path.of("src/test/resources/content-link-check.mjs");

  /**
   * Runs the extension itself under node; skipped where no node is on the path.
   * Mutants: the date not split from its series; the date not passed on.
   *
   * @param directory where the extension and its cases are copied
   * @throws IOException when a file can't be copied or node's output read
   * @throws InterruptedException when the wait for node is interrupted
   */
  @Test
  void aDateOfASeriesOpensOverThePage(@TempDir Path directory) throws IOException, InterruptedException {
    assumeTrue(nodeRuns(), "no node on the path");
    Files.copy(EXTENSION, directory.resolve("extensions.mjs"));
    Files.copy(CHECK, directory.resolve("check.mjs"));

    Process node = new ProcessBuilder("node", "check.mjs").directory(directory.toFile()).redirectErrorStream(true).start();
    assertTrue(node.waitFor(60, TimeUnit.SECONDS), "node ends");
    assertEquals("OK", new String(node.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim());
  }

  /**
   * @return whether node is on the path
   * @throws InterruptedException when the wait for node is interrupted
   */
  private static boolean nodeRuns() throws InterruptedException {
    try {
      return new ProcessBuilder("node", "--version").start().waitFor() == 0;
    } catch (IOException e) {
      return false;
    }
  }

}
