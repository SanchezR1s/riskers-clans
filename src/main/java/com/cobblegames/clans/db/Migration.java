package com.cobblegames.clans.db;

/** One versioned, ADDITIVE migration (design 10.3): new tables or columns only, never rename or drop. SQL lives in resources. */
public record Migration(int version, String name, String resource) {}
