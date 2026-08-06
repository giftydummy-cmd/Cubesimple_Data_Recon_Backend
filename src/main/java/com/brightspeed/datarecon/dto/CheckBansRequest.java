package com.brightspeed.datarecon.dto;

import java.util.List;

/**
 * Body of {@code POST /check-bans}.
 *
 * <pre>{@code
 * { "bans": ["BAN001", "BAN002", "BAN003"] }
 * }</pre>
 */
public record CheckBansRequest(List<String> bans) {
}
