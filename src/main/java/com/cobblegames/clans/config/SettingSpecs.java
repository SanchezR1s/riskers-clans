package com.cobblegames.clans.config;

import com.cobblegames.clans.model.SettingKeys;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Registry of every clan_settings key (F4). Backs seeding of missing rows, validation in {@code AdminService.setSetting} and the
 * /clanadmin config listing. Defaults equal the previous code literals (WeekTuning and the membership rules), so seeding a missing row never
 * changes behaviour. Pure and immutable.
 */
public final class SettingSpecs {
    private SettingSpecs() {}

    private static final long DAY = 86_400L;
    private static final Map<String, SettingSpec> ALL = new LinkedHashMap<>();

    private static void add(SettingSpec s) { ALL.put(s.key(), s); }

    /** Keys of the membership rules group (read live by MembershipRules.apply). */
    public static final class MembershipKeys {
        private MembershipKeys() {}
        public static final String MAX_OFFICERS = "maxOfficers";
        public static final String INVITE_TTL_SECONDS = "inviteTtlSeconds";
        public static final String REQUEST_TTL_DAYS = "requestTtlDays";
        public static final String LEAVE_COOLDOWN_DAYS = "leaveCooldownDays";
        public static final String KICK_REINVITE_DAYS = "kickReinviteDays";
        public static final String LEADER_XFER_COOLDOWN_DAYS = "leaderXferCooldownDays";
        public static final String DISBAND_DELAY_HOURS = "disbandDelayHours";
        public static final String INACTIVE_LEADER_DAYS = "inactiveLeaderDays";
        public static final String OFFICER_ELIGIBLE_DAYS = "officerEligibleDays";
        public static final String RECLAIM_WINDOW_DAYS = "reclaimWindowDays";
        public static final String NAME_RESERVATION_DAYS = "nameReservationDays";
        public static final String CREATE_AFTER_DISBAND_HOURS = "createAfterDisbandHours";
        public static final String MOTTO_MAX_LEN = "mottoMaxLen";
        public static final String REQUEST_MESSAGE_MAX_LEN = "requestMessageMaxLen";
    }

    static {
        long big = 1_000_000_000_000L;
        add(SettingSpec.num(SettingKeys.TAX_PER_MEMBER, 0, big, "2000", "Impuesto semanal por miembro facturado"));
        add(SettingSpec.csv(SettingKeys.TAX_BASE, 5, 0, big, "10000,15000,22500,32500,45000", "Impuesto base semanal por nivel (5 valores, nivel 1..5)"));
        add(SettingSpec.num(SettingKeys.CREATE_COST, 0, big, "50000", "Coste de fundar un clan"));
        add(SettingSpec.csv(SettingKeys.LEVEL_COSTS, 4, 0, big, "25000,75000,200000,400000", "Coste de subir a los niveles 2..5 (4 valores)"));
        add(SettingSpec.csv(SettingKeys.LEVEL_XP, 4, 0, big, "2000,6000,14000,30000", "XP acumulada necesaria para los niveles 2..5 (4 valores)"));
        add(SettingSpec.csv(SettingKeys.LEVEL_SLOTS, 5, 1, 200, "10,15,20,25,30", "Plazas por nivel 1..5 (5 valores)"));
        add(SettingSpec.num(SettingKeys.TAG_CHANGE_COST, 0, big, "12500", "Coste de cambiar el tag"));
        add(SettingSpec.num(SettingKeys.RENAME_COST, 0, big, "50000", "Coste de renombrar el clan"));
        add(SettingSpec.num(SettingKeys.REROLL_COST, 0, big, "15000", "Coste de relanzar las misiones"));
        add(SettingSpec.num(SettingKeys.MIN_DEP_SHARE_PCT, 0, 100, "50", "Porcentaje minimo del deposito que cuenta para el banco"));
        add(SettingSpec.num(SettingKeys.DEPOSIT_MIN, 0, big, "1000", "Deposito minimo"));
        add(SettingSpec.num(SettingKeys.DEPOSIT_MAX, 0, big, "500000", "Deposito maximo por operacion"));
        add(SettingSpec.num(SettingKeys.DEPOSIT_DAILY_MAX, 0, big, "2000000", "Deposito maximo diario por jugador"));
        add(SettingSpec.num(SettingKeys.DEPOSIT_COOLDOWN_S, 0, 3600, "5", "Segundos entre depositos"));
        add(SettingSpec.num(SettingKeys.FOUNDER_WEEKS, 0, 52, "2", "Semanas gratis de impuesto tras fundar"));
        add(SettingSpec.bool(SettingKeys.AUTO_DISBAND, "false", "Disolver automaticamente clanes con impago maximo"));
        add(SettingSpec.bool(SettingKeys.FROZEN_ALL, "false", "Interruptor de emergencia: congela todo"));
        add(SettingSpec.num(SettingKeys.PERSONAL_GOAL_PTC, 0, 1_000_000, "200", "Meta personal semanal en PtC"));
        add(SettingSpec.num(SettingKeys.PERSONAL_GOAL_MIN_TYPES, 0, 20, "2", "Tipos de mision distintos que exige la meta personal"));
        add(SettingSpec.num(SettingKeys.PERSONAL_GOAL_PER_TYPE, 0, 1_000_000, "40", "PtC minimos por tipo para la meta personal"));
        add(SettingSpec.num(SettingKeys.ITEM_RECIPIENTS_PER_CLAN, 0, 1000, "8", "Receptores de premios de objetos por clan"));
        add(SettingSpec.num(SettingKeys.ITEM_WEEKLY_BUDGET, 0, 1_000_000, "200", "Presupuesto semanal de premios de objetos"));
        add(SettingSpec.num(SettingKeys.DISSOLVE_BANK_THRESHOLD, 0, big, "100000", "Banco a partir del cual se exige un segundo oficial para disolver"));
        add(SettingSpec.json(SettingKeys.TIER_GROUPS, SettingKeys.DEFAULT_TIER_GROUPS, "Rango -> grupo de LuckPerms (JSON; _context = contexto)"));
        add(SettingSpec.bool(SettingKeys.COMPOSER_ENABLED, "true", "Compositor del apodo en el chat (interruptor)"));
        add(SettingSpec.bool(SettingKeys.TAG_NEEDS_RANK, "true", "Tag del clan junto al nombre (chat, tablist, encima de la cabeza) solo para jugadores con rango de pago"));
        add(SettingSpec.bool(SettingKeys.CRACKED_LEADER_RANK, "true", "El rango de pago de un lider no premium cuenta para las ventajas del tag del clan (false = solo ruta por nivel)"));
        add(SettingSpec.num(SettingKeys.COMPOSER_MAX_LENGTH, 8, 64, "32", "Maximo de caracteres visibles del apodo compuesto"));
        // WeekTuning keys (defaults = the literals that used to live in code)
        add(SettingSpec.num("qualifyMinPlaytimeHours", 0, 1000, "2", "Horas de juego para clasificar a un miembro"));
        add(SettingSpec.num("qualifyMinClanHours", 0, 10_000, "24", "Horas en el clan para clasificar"));
        add(SettingSpec.num("itemMinPlaytimeHours", 0, 10_000, "10", "Horas de juego para recibir premios de objetos"));
        add(SettingSpec.num("missionPrize", 0, big, "15000", "Premio por mision completada"));
        add(SettingSpec.num("allMissionsBonus", 0, big, "25000", "Bonus por completar todas las misiones"));
        add(SettingSpec.num("goalBonusPerMember", 0, big, "3000", "Bonus por miembro que cumple la meta"));
        add(SettingSpec.csv("rankPrizeGold", 3, 0, big, "250000,150000,80000", "Premios Oro puestos 1..3"));
        add(SettingSpec.csv("rankPrizeSilver", 3, 0, big, "180000,110000,60000", "Premios Plata puestos 1..3"));
        add(SettingSpec.csv("rankPrizeBronze", 3, 0, big, "100000,60000,35000", "Premios Bronce puestos 1..3"));
        add(SettingSpec.num("xpPerMission", 0, 1_000_000, "150", "XP por mision"));
        // Real-time clan XP (0.1.6). All OFF / safe by default; see CONFIG_REFERENCE.md "XP en vivo"
        add(SettingSpec.bool("xpLiveEnabled", "false", "XP del clan en vivo (mision completada y XP de PtC al instante). Solo actua si TODOS los nodos de xpLiveFullNodes corren 0.1.6"));
        add(SettingSpec.str("xpLiveFullNodes", "survival,survival2", "Ids de nodo (config.json nodeId) que cierran la semana / escriben progreso; solo estos se comprueban para la compuerta de version"));
        add(SettingSpec.num("xpLiveSweepSec", 30, 3600, "300", "Segundos entre barridos que detectan progreso nuevo (solo FULL)"));
        add(SettingSpec.num("xpLiveFullPassSec", 300, 7200, "1800", "Segundos entre pasadas completas (cualificacion que llega solo por el paso del tiempo)"));
        add(SettingSpec.num("xpLiveMinGapSec", 0, 600, "10", "Segundos minimos entre dos acreditaciones en vivo del mismo clan"));
        add(SettingSpec.num("xpLiveGateTickSec", 5, 300, "30", "Segundos entre evaluaciones de la compuerta de version / publicacion del credito de la semana (cada nodo)"));
        add(SettingSpec.num("xpLiveGateCacheSec", 5, 600, "60", "Segundos que una acreditacion reutiliza la lectura de la compuerta antes de volver a leer clan_nodes"));
        add(SettingSpec.num("xpLiveBatchSize", 1, 100, "10", "Clanes por lote en un barrido (una transaccion por clan; entre lotes se cede el hilo de la base)"));
        add(SettingSpec.num("xpLiveBatchPauseMs", 0, 5000, "100", "Pausa en milisegundos entre dos lotes de un barrido"));
        add(SettingSpec.num("xpLiveFirstSweepSec", 0, 600, "20", "Segundos tras arrancar el nodo antes del primer barrido (se suma un reparto fijo por nodo de 0 a 59 s)"));
        add(SettingSpec.str("xpLiveMinVersion", "0.1.6", "Version minima de RiskersClans que deben tener los nodos de xpLiveFullNodes"));
        add(SettingSpec.bool("lideresHookLive", "false", "Gyms 1.8.3.2 ya avisa a los clanes en los nodos de combate: muestra el texto nuevo de la mision Lideres"));
        // Clan chat (0.1.6): /cc, /clan chat. See CONFIG_REFERENCE.md "Chat de clan"
        add(SettingSpec.bool(SettingKeys.CHAT_ENABLED, "true", "Chat de clan (/cc, /clan chat) encendido en todos los nodos"));
        add(SettingSpec.bool(SettingKeys.CHAT_TOGGLE_INTERCEPT, "true", "El modo /cc activado desvia lo que el jugador escribe en el chat normal al clan (apagado = solo /cc <mensaje>)"));
        add(SettingSpec.num(SettingKeys.CHAT_MAX_LENGTH, 8, 256, "200", "Maximo de caracteres de un mensaje de clan (despues de quitar codigos de formato)"));
        add(SettingSpec.num(SettingKeys.CHAT_COOLDOWN_MS, 0, 60_000, "1500", "Milisegundos minimos entre dos mensajes de clan del mismo jugador"));
        add(SettingSpec.bool(SettingKeys.CHAT_LOG_ENABLED, "true", "Guardar cada mensaje de clan en logs/riskersclans-chat.log (un fichero por nodo, hilo propio)"));
        add(SettingSpec.num(SettingKeys.CHAT_LOG_MAX_KB, 64, 102_400, "5120", "Tamano en KB a partir del cual se rota el log del chat de clan"));
        add(SettingSpec.num(SettingKeys.CHAT_LOG_KEEP, 1, 20, "5", "Ficheros rotados que se conservan del log del chat de clan"));
        add(SettingSpec.num(SettingKeys.CHAT_REDIS_WARN_SEC, 5, 3600, "120", "Segundos minimos entre dos avisos de 'otros servidores podrian no recibirlo' al mismo jugador"));
        add(SettingSpec.num(SettingKeys.CHAT_TOGGLE_TTL_HOURS, 1, 720, "168", "Horas que Redis recuerda el modo /cc activado de un jugador al cambiar de servidor"));
        add(SettingSpec.bool(SettingKeys.CHAT_SPY_AUTO, "true", "El staff con el permiso riskers_clans.chat.spy ve los chats de todos los clanes sin escribir nada (apagado = hay que activarlo con /clanadmin espiar en cada sesion)"));
        // Clan base (0.1.7): /clan base fijar|ir|ver|borrar, alias /clan home
        add(SettingSpec.bool(SettingKeys.HOME_ENABLED, "true", "Base del clan (/clan base, /clan home) encendida; apagado = nadie puede fijarla ni ir"));
        add(SettingSpec.num(SettingKeys.HOME_SET_ROLE, 1, 2, "1", "Quien puede fijar o borrar la base: 1 = solo el lider, 2 = lider y oficiales"));
        add(SettingSpec.num(SettingKeys.HOME_WARMUP, 0, 60, "5", "Segundos de espera quieto antes del teleport a la base (0 = inmediato)"));
        add(SettingSpec.num(SettingKeys.HOME_COOLDOWN, 0, 86_400, "300", "Segundos entre dos teleports a la base del mismo jugador (cuenta desde que llega)"));
        add(SettingSpec.num(SettingKeys.HOME_MOVE_TENTHS, 1, 50, "5", "Distancia (en decimas de bloque) que puede moverse durante la espera antes de cancelar el teleport"));
        add(SettingSpec.str(SettingKeys.HOME_BLOCKED_DIMS, "minigame:minigame,cobbleroyale:arena,minecraft:areazero,dawndungeons:expeditions", "Dimensiones (separadas por coma) donde no se puede fijar la base ni usarla (ni salir de ellas con ella)"));
        add(SettingSpec.bool(SettingKeys.HOME_USE_GUARD, "true", "Sumar tambien las dimensiones cerradas de config/cobblegames-essentials-guard.json (blockedTeleportDimensions)"));
        // Clan block shop (0.1.8): /clan tienda. Leader and officers pay building blocks from the clan bank at the server shop's price
        add(SettingSpec.bool(SettingKeys.SHOP_ENABLED, "false", "Tienda de bloques del clan (/clan tienda) encendida; apagado = nadie compra"));
        add(SettingSpec.num(SettingKeys.SHOP_ROLE, 1, 2, "2", "Quien puede comprar bloques con el banco del clan: 1 = solo el lider, 2 = lider y oficiales"));
        add(SettingSpec.num(SettingKeys.SHOP_PRICE_PCT, 50, 1000, "100", "Precio de la tienda del clan en % del precio de la tienda de bloques del servidor (100 = igual)"));
        add(SettingSpec.num(SettingKeys.SHOP_MAX_UNITS, 1, 2304, "2304", "Maximo de bloques por compra (2304 = un inventario lleno)"));
        add(SettingSpec.num(SettingKeys.SHOP_OFFICER_DAILY_MAX, 0, 1_000_000_000L, "250000", "Tope diario (hora de Chile) que un OFICIAL puede gastar del banco en bloques; 0 = sin tope. El lider no tiene tope"));
        add(SettingSpec.str(SettingKeys.SHOP_SOURCE_PREFIX, "tienda_bloques_", "Prefijo de los menus de config/skiesguis/guis de donde la tienda del clan lee bloques y precios"));
        add(SettingSpec.num(SettingKeys.SHOP_CLAN_WEEKLY_MAX, 0, 1_000_000_000L, "400000", "Tope semanal (desde el lunes 00:00, hora de Chile) que TODO el clan, lider incluido, puede gastar del banco en bloques; 0 = sin tope"));
        add(SettingSpec.num(SettingKeys.SHOP_ANNOUNCE_MIN, 0, 1_000_000_000L, "2000", "Coste minimo de una compra para avisarla a todo el clan (las menores solo quedan en la auditoria)"));
        add(SettingSpec.bool(SettingKeys.SHOP_ANNOUNCE, "true", "Avisar al clan de cada compra de bloques con el banco"));
        add(SettingSpec.num("xpAllMissions", 0, 1_000_000, "250", "XP por completar todas las misiones"));
        add(SettingSpec.csv("xpRank", 3, 0, 1_000_000, "600,400,250", "XP por puesto 1..3"));
        add(SettingSpec.num("xpRivalWinPct", 0, 100, "10", "Bonus de XP (%) por ganar al rival"));
        add(SettingSpec.num("xpStreakPctPerWeek", 0, 100, "5", "Bonus de XP (%) por semana de racha"));
        add(SettingSpec.num("xpStreakMaxPct", 0, 500, "20", "Tope del bonus de racha (%)"));
        add(SettingSpec.bool("happyHourEnabled", "true", "Hora feliz activa"));
        add(SettingSpec.num("happyHourPct", 100, 300, "150", "Multiplicador de la hora feliz en % (150 = x1.5; tope 300 = x3, el maximo que aplican las misiones)"));
        add(SettingSpec.num("prizeMaxAgeDays", 1, 365, "21", "Dias tras los que un premio pendiente caduca"));
        add(SettingSpec.str("prizePreset.RANK_1", "clans_rank_1", "Preset de Courier del puesto 1"));
        add(SettingSpec.str("prizePreset.RANK_2", "clans_rank_2", "Preset de Courier del puesto 2"));
        add(SettingSpec.str("prizePreset.RANK_3", "clans_rank_3", "Preset de Courier del puesto 3"));
        add(SettingSpec.str("prizePreset.MISSIONS", "clans_missions", "Preset de Courier de misiones"));
        // Membership rules (C3)
        add(SettingSpec.num(MembershipKeys.MAX_OFFICERS, 0, 20, "3", "Maximo de oficiales por clan (bajarlo no degrada a nadie)"));
        add(SettingSpec.num(MembershipKeys.INVITE_TTL_SECONDS, 30, 7 * DAY, "300", "Segundos de validez de una invitacion (solo las nuevas)"));
        add(SettingSpec.num(MembershipKeys.REQUEST_TTL_DAYS, 1, 90, "7", "Dias de validez de una solicitud (solo las nuevas)"));
        add(SettingSpec.num(MembershipKeys.LEAVE_COOLDOWN_DAYS, 0, 90, "3", "Dias de espera tras abandonar un clan"));
        add(SettingSpec.num(MembershipKeys.KICK_REINVITE_DAYS, 0, 90, "7", "Dias antes de poder reinvitar a un expulsado"));
        add(SettingSpec.num(MembershipKeys.LEADER_XFER_COOLDOWN_DAYS, 0, 90, "7", "Dias de espera tras ceder el liderazgo"));
        add(SettingSpec.num(MembershipKeys.DISBAND_DELAY_HOURS, 1, 24 * 30, "72", "Horas de espera para disolver un clan"));
        add(SettingSpec.num(MembershipKeys.INACTIVE_LEADER_DAYS, 1, 365, "21", "Dias de inactividad tras los que el lider pierde el cargo"));
        add(SettingSpec.num(MembershipKeys.OFFICER_ELIGIBLE_DAYS, 0, 365, "14", "Dias como miembro para poder heredar el liderazgo"));
        add(SettingSpec.num(MembershipKeys.RECLAIM_WINDOW_DAYS, 0, 90, "7", "Dias que tiene el lider anterior para reclamar el clan"));
        add(SettingSpec.num(MembershipKeys.NAME_RESERVATION_DAYS, 0, 365, "30", "Dias que se reserva el nombre de un clan disuelto"));
        add(SettingSpec.num(MembershipKeys.CREATE_AFTER_DISBAND_HOURS, 0, 24 * 90, "0", "Horas de espera para fundar otro clan tras disolver (0 = ninguna)"));
        add(SettingSpec.num(MembershipKeys.MOTTO_MAX_LEN, 8, 96, "48", "Largo maximo del lema"));
        add(SettingSpec.num(MembershipKeys.REQUEST_MESSAGE_MAX_LEN, 8, 96, "96", "Largo maximo del mensaje de solicitud"));
        add(SettingSpec.num("confirmSeconds", 5, 300, "30", "Segundos de validez de las confirmaciones escritas (disolver, traspasar)"));
        // C3 rest + C11 (live through LiveRules)
        add(SettingSpec.num("tagChangeCooldownDays", 0, 90, "7", "Dias de espera entre cambios de tag"));
        add(SettingSpec.num(com.cobblegames.clans.tag.ClanRenameService.COOLDOWN_KEY, 0, 365, "30", "Dias de espera entre renombres del clan"));
        add(SettingSpec.num("tierGraceDays", 0, 90, "7", "Dias de gracia al perder el rango el lider (solo las gracias que empiecen despues)"));
        add(SettingSpec.num("tagMinLen", 1, 12, "2", "Largo minimo del tag"));
        add(SettingSpec.num("tagMaxLen", 1, 12, "5", "Largo maximo del tag (tope 12: Carbon y TAB)"));
        add(SettingSpec.num("nameMinLen", 1, 32, "3", "Largo minimo del nombre del clan"));
        add(SettingSpec.num("nameMaxLen", 1, 32, "16", "Largo maximo del nombre del clan (tope 32: columna de la BD)"));
        add(SettingSpec.num("taxMinBilledMembers", 0, 50, "3", "Miembros minimos que se facturan (un duo paga como este numero)"));
        add(SettingSpec.num("taxDisbandAtUnpaid", 2, 12, "4", "Cierre impagado en el que se disuelve el clan (1 = gracia, hasta ahi congelado)"));
        add(SettingSpec.num("taxPauseCooldownWeeks", 1, 104, "12", "Semanas entre pausas de impuesto"));
        add(SettingSpec.num("rankMemberCap", 1, 1_000_000, "600", "Tope de PtC por miembro en el ranking (afecta la semana en curso)"));
        add(SettingSpec.num("rankNormalizeN", 1, 1000, "10", "Miembros de referencia de la normalizacion del ranking (afecta la semana en curso)"));
        add(SettingSpec.num("rankMinClansPerDivision", 1, 1000, "4", "Clanes minimos para que una division tenga ranking propio"));
        add(SettingSpec.num("rankWinsForPromotion", 1, 52, "2", "Victorias seguidas que fuerzan el ascenso de division"));
        add(SettingSpec.str("divisionMinLevels", LiveRules.DEF_DIVISIONS, "Nivel de clan donde empiezan Bronce, Plata y Oro (3 niveles crecientes)"));
        add(SettingSpec.str("levelTags", LiveRules.DEF_LEVEL_TAGS, "Nivel de tag (0..5) que desbloquea cada nivel de clan 1..N"));
        add(SettingSpec.num("extraMissionFromLevel", 1, 50, "4", "Nivel de clan desde el que se anade la cuarta mision de especialidad"));
        add(SettingSpec.num("weekCloseDelayMinutes", 0, 360, "10", "Minutos tras el lunes 00:00 en que cierra la semana (se rechaza durante un cierre)"));
        add(SettingSpec.str("happyHourWindows", LiveRules.DEF_HAPPY, "Ventanas de hora feliz: DIA HH:MM-HH:MM separadas por coma (MON..SUN, hora de Chile, hasta 6)"));
        add(SettingSpec.num("streakMinDonePct", 1, 100, "75", "Porcentaje de misiones obligatorias para sumar semana de racha"));
        add(SettingSpec.num("crownDays", 1, 60, "7", "Dias que dura la corona semanal"));
        add(SettingSpec.num("passXpBonusGold", 0, 100, "10", "Porcentaje extra de XP del Pase para clanes con corona de oro (Top 1 semanal; 0 = apagado)"));
        add(SettingSpec.num("passXpBonusSilver", 0, 100, "7", "Porcentaje extra de XP del Pase para clanes con corona de plata (Top 2 semanal; 0 = apagado)"));
        add(SettingSpec.num("passXpBonusBronze", 0, 100, "5", "Porcentaje extra de XP del Pase para clanes con corona de bronce (Top 3 semanal; 0 = apagado)"));
        add(SettingSpec.num("passXpBonusMinClanHours", 0, 720, "24", "Horas minimas en el clan para recibir el bono de XP del Pase (anti clan-hopping)"));
        add(SettingSpec.num("claimsMaxPerOwner", 1, 10_000, "64", "Claims compartidos maximos por jugador"));
        add(SettingSpec.num("rankingPageSize", 1, 50, "10", "Lineas por pagina de /clan ranking"));
        add(SettingSpec.num("directoryPageSize", 1, 50, "8", "Clanes por pagina de /clan buscar"));
        add(SettingSpec.num("adminContributeMax", 1, 1_000_000_000L, "10000", "Maximo de puntos de un /clanadmin contribuir"));
        add(SettingSpec.bool("itemRequireOnlineMode", "false", "Los premios de objetos exigen cuenta premium (online-mode)"));
        add(SettingSpec.str("composerSeparator", " ", "Separador entre tag, insignia y nombre en el apodo compuesto (1-3 caracteres)"));
        add(SettingSpec.str("composerDropOrder", LiveRules.DEF_DROP_ORDER, "Orden en que se recortan las partes del apodo si no cabe: emoji,badge o badge,emoji"));
    }

    public static Map<String, SettingSpec> all() { return java.util.Collections.unmodifiableMap(ALL); }
    public static Optional<SettingSpec> find(String key) { return Optional.ofNullable(ALL.get(key)); }

    /** Seed map: key -> default for every registered key. */
    public static Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();
        ALL.values().forEach(s -> m.put(s.key(), s.def()));
        return m;
    }

    /** True for keys that may be written without a spec (free-form extensions). */
    public static boolean freeForm(String key) { return key.startsWith("x.") || key.startsWith("prizePreset."); }

    /** Validates a write. {@code current} is the snapshot in force (cross-key checks). Returns a Spanish error or null. */
    public static String validate(String key, String value, ClanSettings current) {
        SettingSpec s = ALL.get(key);
        if (s == null) {
            if (freeForm(key)) return value != null && value.length() <= 255 ? null : key + " es demasiado largo";
            return "Clave desconocida: " + key + " (usa /clanadmin config para ver las validas; las propias empiezan por x.)";
        }
        String err = s.check(value);
        if (err != null) return err;
        err = LiveRules.validateExtra(key, value, current);
        if (err != null) return err;
        if (current != null && key.equals(SettingKeys.LEVEL_SLOTS)) {
            int n = value.split(",", -1).length;
            if (n != current.csv(SettingKeys.LEVEL_SLOTS).length) {
                return "levelSlots define el numero de niveles; cambiarlo exige cambiar tambien taxBase (N), levelCosts y levelXp (N-1)";
            }
        }
        return null;
    }

    /** Rows present in the DB that no spec knows (listed on the first run, never rejected). */
    public static Set<String> unknown(Map<String, String> fromDb) {
        Set<String> out = new TreeSet<>();
        for (String k : fromDb.keySet()) if (!ALL.containsKey(k) && !freeForm(k) && !k.equals("settings_version")) out.add(k);
        return out;
    }

    /** Listing lines for /clanadmin config. */
    public static List<String> describe(ClanSettings current) {
        List<String> out = new ArrayList<>();
        for (SettingSpec s : ALL.values()) {
            String cur = current.raw().getOrDefault(s.key(), s.def());
            String shown = cur.length() > 60 ? cur.substring(0, 57) + "..." : cur;
            out.add(s.key() + " = " + shown + " (defecto " + (s.def().length() > 40 ? "..." : s.def()) + ", " + s.rangeText() + ")");
        }
        return out;
    }
}
