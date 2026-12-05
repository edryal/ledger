/**
 * The demo dashboard at {@code /demo}: a page that drives the public API and shows the ledger live, plus a burst
 * endpoint that fires many real requests at once. Everything here exists only with the {@code demo} profile.
 *
 * <p>This module reads and writes no tables. It talks to the app only through its public HTTP API, like a client.
 * The few demo actions that must change data directly (tampering, fast-forwarding time) live in the module that owns
 * the data.
 */
package org.codeberg.edryal.ledger.demo;
