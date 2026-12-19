package com.cobblegames.clans.model;

import java.util.UUID;

/**
 * One Flan claim its OWNER shared with their clan (clan_shared_claims). Claims are per server, so the key is (serverId, claimId); claimId is
 * Flan's own claim UUID. ownerUuid is the Flan owner at share time: the access check also requires it to be the CURRENT Flan owner and a
 * CURRENT member of clanId. dimension/label are display data for /clan claim lista only.
 */
public record SharedClaim(String serverId, UUID claimId, UUID ownerUuid, long clanId, String dimension, String label, long createdAt) {}
