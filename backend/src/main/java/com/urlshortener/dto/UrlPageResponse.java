package com.urlshortener.dto;

import java.util.List;

/**
 * One page of links. To get the next page, call again with ?cursor=nextCursor.
 * nextCursor is null on the last page.
 */
public record UrlPageResponse(List<UrlResponse> items, Long nextCursor) {
}
