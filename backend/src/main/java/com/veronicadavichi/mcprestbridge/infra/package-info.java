/**
 * Cross-cutting infrastructure grouped by layer: {@code controller} (probes),
 * {@code service} (audit, cleanup, IDs, worker lease, startup validators),
 * {@code mapper} (dialect/audit/cleanup SQL), {@code entity}/{@code dto}
 * (projections and audit events), {@code config} (MyBatis plugins/session
 * factories), {@code context} (tenant context) and {@code util} (clock/audit
 * helpers).
 */
package com.veronicadavichi.mcprestbridge.infra;
