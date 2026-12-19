# RiskersClans: referencia de configuracion

Documento para el dueno. Todo se cambia sin reiniciar salvo lo indicado en la seccion 5.
**Estado de esta entrega**: los bloques C1 a C12 y las bases F1 a F4 estan hechos salvo lo que se lista, con su motivo, en la seccion 8.

## 1. Como cambiar un valor

1. Edita el fichero (en `config/RiskersClans/`) o usa `/clanadmin config <clave> <valor>` para los ajustes de reglas.
2. Ejecuta `/clanadmin recargar` y lee el informe: una linea por fichero (`OK ...`, `AVISO ...`, `IGNORADO ...`, `ERROR ...`).
3. Un fichero con `ERROR` **rechaza toda la recarga**: se mantienen los valores anteriores y nada queda a medias.
4. Los ajustes `clan_settings` (`/clanadmin config`) se aplican en **todos los nodos** en unos segundos (evento SETTINGS). Los ficheros se recargan **por nodo** con `/clanadmin recargar`, o en todos con `/clanadmin recargar todos` (cada nodo lo aplica en su siguiente latido, ver 3.9).
5. Ficheros con tildes o glifos: **subelos**, no los pegues (el panel de Pterodactyl se come caracteres).

## 2. Mapa de ficheros

| Fichero | Contenido | Quien lo lee | Estado |
|---|---|---|---|
| `clan_settings` (BD) | Reglas, costes, esperas, premios, XP | todos los nodos | HECHO (registro con rangos) |
| `messages_es.json` | Todo el texto al jugador, colores de estilo | todos los nodos con comandos | HECHO |
| `menus.json` | Apertura de menus de Ceremony y reglas de seleccion | todos los nodos con comandos | HECHO |
| `tag_catalog.json` | Items de tag, look del render, efectos, escalera de rangos | cada nodo | HECHO (3.4) |
| `badwords.json` | Palabras vetadas, reservadas y parametros del detector | cada nodo | HECHO (3.5) |
| `mission_pool.json` | Misiones: metas, caps, textos, pesos, generador | cada nodo (el pool solo se carga en los nodos con misiones o con trabajadores semanales: en un nodo solo de pantalla/lobby `label`/`description` NO se aplican y se ve el texto por defecto) | HECHO (3.6) |
| `config.json` | Cableado del nodo: permisos, courier, pool, periodos de sync | cada nodo | HECHO (3.4 primera tabla) |
| `announcements.json` | Horario, audiencia y color de los avisos semanales | nodos FULL | HECHO (3.7, overlay) |
| `tuning.json` | Periodos, retencion y reservas de ESTE nodo | cada nodo | HECHO (3.8, overlay) |

Los tres ficheros nuevos de esta entrega (3.4 a 3.6) **no son overlays**: siguen siendo el fichero completo de siempre y los campos nuevos son opcionales. Un fichero antiguo sin ellos rige con los defectos del codigo (el mismo comportamiento de antes); el fichero por defecto que escribe el jar en una instalacion nueva ya los trae con sus valores. Un valor invalido **rechaza toda la recarga** (`ERROR tag_catalog.json: ...`) y se mantiene el fichero anterior.

`messages_es.json` y `menus.json` son **overlays**: el jar escribe un fichero casi vacio la primera vez y TU fichero solo contiene lo que cambies. Lo que falta usa el texto/valor del jar, asi que un jar nuevo mejora tambien las claves que no tocaste (no quedan congeladas). El listado completo de claves esta en `messages_es.defaults.json` y `menus.defaults.json` (referencia generada, se reescribe en cada recarga: no la edites, copia las claves que quieras cambiar). `menus.json` se fusiona en profundidad: `"menus": {"leader": "x"}` cambia solo esa entrada; las listas (`rules`) se reemplazan enteras. `/clanadmin catalogo diff` lista tus claves que el jar no conoce (errores de escritura) y las que sobreescriben el jar. Ambos ficheros se leen al arrancar aunque la BD este caida.

## 3. Tablas por fichero

### 3.1 `clan_settings` (`/clanadmin config`)

`/clanadmin config` lista todas las claves con valor, defecto y rango. `/clanadmin config <clave>` muestra una. `/clanadmin config reset <clave>` vuelve al defecto. Las claves desconocidas se **rechazan** (las tuyas deben empezar por `x.`), y un valor no numerico o fuera de rango se rechaza con el rango permitido. Las filas desconocidas que ya existian en la BD se listan en el log al arrancar y se respetan. Al arrancar un nodo FULL se siembran con su defecto las claves sin fila (nunca se pisa una fila existente).

Reglas de membresia (todas en vivo, invitaciones y solicitudes ya creadas conservan su plazo; **la espera de disolucion, la inactividad del lider, los dias de oficial, la ventana de reclamo y la reserva de nombre se miden con el valor actual**, asi que cambiarlos tambien afecta a lo pendiente; los textos al jugador siguen estos valores solos):

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `maxOfficers` | 3 | 0..20 | bajarlo no degrada a nadie; solo bloquea nuevas promociones |
| `inviteTtlSeconds` | 300 | 30..604800 | validez de la invitacion |
| `requestTtlDays` | 7 | 1..90 | validez de la solicitud |
| `leaveCooldownDays` | 3 | 0..90 | espera tras abandonar (el mensaje `ok.left` muestra este valor) |
| `kickReinviteDays` | 7 | 0..90 | |
| `leaderXferCooldownDays` | 7 | 0..90 | |
| `disbandDelayHours` | 72 | 1..720 | |
| `inactiveLeaderDays` | 21 | 1..365 | |
| `officerEligibleDays` | 14 | 0..365 | |
| `reclaimWindowDays` | 7 | 0..90 | |
| `nameReservationDays` | 30 | 0..365 | |
| `createAfterDisbandHours` | 0 | 0..2160 | 0 = sin espera |
| `mottoMaxLen` | 48 | 8..96 | tope: columna de la BD |
| `requestMessageMaxLen` | 96 | 8..96 | tope: columna de la BD |

Resto del registro (defecto = el valor que antes estaba en codigo): `taxPerMember`, `taxBase` (5 valores), `createCost`, `levelCosts` (4), `levelXp` (4), `levelSlots` (5), `tagChangeCost`, `renameCost`, `rerollCost`, `minDepositSharePct`, `depositMin/Max/DailyMax`, `depositCooldownSeconds`, `founderTaxFreeWeeks`, `autoDisband`, `frozen_all`, `personalGoalPtc/MinTypes/PerType`, `itemRecipientsPerClan`, `itemWeeklyBudget`, `dissolveBankThreshold`, `tierGroups` (JSON), `composerEnabled`, `composerMaxLength`, `tagNeedsRank`, y las de la semana: `qualifyMinPlaytimeHours`, `qualifyMinClanHours`, `itemMinPlaytimeHours`, `missionPrize`, `allMissionsBonus`, `goalBonusPerMember`, `rankPrizeGold/Silver/Bronze` (3 valores), `xpPerMission`, `xpAllMissions`, `xpRank` (3), `xpRivalWinPct`, `xpStreakPctPerWeek`, `xpStreakMaxPct`, `happyHourEnabled`, `happyHourPct`, `prizeMaxAgeDays`, `prizePreset.RANK_1..3` y `prizePreset.MISSIONS`. Cambiar `levelSlots` (numero de niveles) se rechaza: exige cambiar tambien `taxBase`, `levelCosts` y `levelXp`.

Reglas de etiqueta, impuesto, ranking, calendario, UI y compositor (C3 resto + C11; todas en vivo en todos los nodos, leidas del `LiveRules` que reconstruye cada cambio de ajustes, sin I/O). Un valor invalido se rechaza con el rango; una fila invalida ya existente en la BD se ignora y rige el defecto. Los plazos ya estampados (cooldown de tag, gracias de rango en curso, pausas usadas) conservan su fecha.

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `tagChangeCooldownDays` | 7 | 0..90 | espera entre cambios de tag |
| `renameCooldownDays` | 30 | 0..365 | espera entre renombres del clan (`/clan renombrar`, 0.1.3; se lee de la ultima fila `clan_rename` de la auditoria) |
| `tierGraceDays` | 7 | 0..90 | gracia al perder el rango el lider; solo las gracias que empiecen despues |
| `tagMinLen` / `tagMaxLen` | 2 / 5 | 1..12, min <= max | tope 12: Carbon y TAB. Tags ya creados no se tocan |
| `nameMinLen` / `nameMaxLen` | 3 / 16 | 1..32, min <= max | tope 32: columna de la BD |
| `taxMinBilledMembers` | 3 | 0..50 | facturacion minima (motor de impuesto y `/clan impuesto`) |
| `taxDisbandAtUnpaid` | 4 | 2..12 | cierre impagado que disuelve (1 = gracia, hasta ahi congelado) |
| `taxPauseCooldownWeeks` | 12 | 1..104 | semanas entre pausas |
| `rankMemberCap` | 600 | 1..1000000 | tope de PtC por miembro (cierre y ranking en vivo). Se rechaza mientras hay una semana sellada sin cerrar |
| `rankNormalizeN` | 10 | 1..1000 | miembros de referencia (`1/sqrt(Nq/N)`). Igual: rechazado durante un cierre |
| `rankMinClansPerDivision` | 4 | 1..1000 | clanes minimos para ranking propio (si no, se funde hacia arriba) |
| `rankWinsForPromotion` | 2 | 1..52 | victorias que fuerzan ascenso |
| `divisionMinLevels` | `1,3,5` | 3 niveles crecientes 1..50 | nivel donde empiezan Bronce, Plata, Oro |
| `levelTags` | `0,1,2,3,5` | 1..50 valores 0..5 | nivel de tag que da cada nivel de clan; mas alla de la lista rige el ultimo |
| `extraMissionFromLevel` | 4 | 1..50 | nivel desde el que hay cuarta mision de especialidad |
| `weekCloseDelayMinutes` | 10 | 0..360 | minutos tras el lunes 00:00 en que cierra la semana. Rechazado durante un cierre |
| `happyHourWindows` | `SAT 18:00-20:00,SUN 12:00-14:00` | hasta 6 ventanas `DIA HH:MM-HH:MM` | dias MON..SUN, hora de Chile, fin hasta 24:00, sin solapes el mismo dia. El contador de misiones, el anuncio (uno por ventana) y el placeholder leen lo mismo; aplica al instante |
| `streakMinDonePct` | 75 | 1..100 | % de misiones obligatorias para sumar racha |
| `crownDays` | 7 | 1..60 | duracion de la corona (los ids de corona siguen en codigo) |
| `claimsMaxPerOwner` | 64 | 1..10000 | tambien el marcador `{max_claims}` |
| `rankingPageSize` / `directoryPageSize` | 10 / 8 | 1..50 | lineas por pagina de `/clan ranking` y `/clan buscar` |
| `adminContributeMax` | 10000 | 1..1000000000 | tope de `/clanadmin contribuir` (se valida al ejecutar) |
| `itemRequireOnlineMode` | false | true/false | true = los premios de objetos exigen cuenta premium. Defecto false = comportamiento de hoy (el plan decia true, que habria cambiado el comportamiento) |
| `composerSeparator` | un espacio | 1..3 caracteres | separador entre tag, insignia y nombre. Los apodos ya puestos cambian al recomponerse |
| `composerDropOrder` | `emoji,badge` | `emoji,badge` o `badge,emoji` | que se recorta primero si el apodo no cabe (el nombre nunca) |

**Un solo escritor del apodo (`composerEnabled`).** `composerEnabled` significa ahora SOLO "poner el tag del clan en el apodo". La parte de Gyms (insignia del lider + nombre) se compone SIEMPRE: el compositor es el unico que escribe el apodo de Carbon en cuanto Carbon esta presente (`NicknameComposerApi.owns()`, no depende del interruptor), y Gyms 1.8.2.1 solo le avisa (`refresh`). Gyms es una fuente que se CONSULTA en el momento de decidir (`LeaderBadgeApi.leaderNickname(uuid, nombre)`, tambien para jugadores desconectados, sin I/O), asi que un lider degradado, reemplazado o con el gimnasio borrado estando desconectado nunca recupera un apodo viejo. Con `composerEnabled false` el apodo queda como el puro de Gyms (o sin apodo) en el siguiente barrido, sin esperas. Si Gyms esta pero aun no construyo su estado, el barrido salta esa ronda y reintenta; sin Gyms solo se compone el tag.

**Tag junto al nombre solo con rango de pago (`tagNeedsRank`, defecto true, dueno 10-26).** El tag del clan en el apodo de Carbon y en los placeholders `tag_chat`, `tag_tab` y `tag_nt` (tablist y encima de la cabeza) solo sale para jugadores que heredan un grupo de `tierGroups` (aprendiz..titan, contexto `_context`). `compose/RankTagGate` lo lee de LuckPerms al entrar (usuario ya cargado en memoria, sin consulta a la BD) y cada `composer.rankRefreshSeconds` (tuning.json, 60): un rango comprado estando conectado aparece en ese plazo. Desconocido o sin LuckPerms = sin tag. `tag_plain`, `tag_preview`, los menus y `/clan info` no cambian. `/clanadmin config tagNeedsRank false` = todos vuelven a llevarlo (el siguiente barrido del compositor lo aplica).

**Propiedad y registro.** Por jugador se guarda (`config/RiskersClans/state/composer_owned.json`, de ESTE nodo, fuera del hash de configuracion, hilo del compositor) la lista de las ultimas `composer.historyDepth` cadenas que el compositor escribio, la mas nueva primero, y se guarda ANTES de llamar a Carbon (si el servidor cae entre medias nunca queda una cadena huerfana). Un apodo actual de Carbon se sobrescribe o se quita solo si esta vacio, o es una de esas cadenas, o su texto plano lleva una insignia de gimnasio actual o retirada (caracteres privados que un jugador no puede escribir). Cualquier otro apodo (con acentos, de staff, de otro mod) no se toca nunca: se deja, se olvida el registro y no se reintenta. Un fallo de Carbon se reintenta en el siguiente barrido. Al entrar cada jugador recibe exactamente una comparacion-y-escritura, lo que tambien limpia un apodo viejo de Gyms sin registro. Un solo cambio en vuelo por jugador. `/clanadmin composer limpiar` (solo con `composerEnabled false`; asincrono, hilo propio) recorre SOLO el registro y, por cada jugador, escribe la forma de Gyms ACTUAL (`leaderNickname(uuid, null)`, tambien desconectados) o quita el apodo; informa en espanol (`admin.composer_scrub_*`) y reintenta repitiendo el comando si hubo fallos. Limites en `tuning.json`: `composer.scrubLoadTimeoutSeconds` y `composer.scrubMaxMinutes`. Ejecutalo en CADA nodo antes de retirar el jar (RUNBOOK seccion 8).


### 3.1b XP del clan en vivo (0.1.6) y texto de Lideres

Todo en `clan_settings` (`/clanadmin config`), en caliente. **Por defecto TODO esta apagado**: con 0.1.6 y los defectos el cierre del lunes y los textos son los de 0.1.5.

| clave | tipo | defecto | significado |
|---|---|---|---|
| `xpLiveEnabled` | bool | `false` | interruptor. Solo actua si ademas la compuerta esta abierta (abajo). Se rechaza ENCENDERLO mientras hay una semana SEALED (cierre en curso) |
| `xpLiveFullNodes` | texto | `survival,survival2` | ids de nodo (`config.json nodeId`) que cierran la semana / escriben progreso. SOLO estos se comprueban. Quitar uno es una decision deliberada (queda en la auditoria de `admin.setting`) |
| `xpLiveMinVersion` | texto | `0.1.6` | version minima numerica (`0.1.10` > `0.1.6`; `0.1.6-dev` < `0.1.6`; ilegible = bloquea) |
| `xpLiveSweepSec` | 30..3600 | `300` | periodo del barrido por cambios (2 lecturas agregadas; solo bloquea clanes cuyo avance cambio) |
| `xpLiveFullPassSec` | 300..7200 | `1800` | pasada completa (cualificacion que llega solo por el paso del tiempo: 2 h de juego / 24 h en el clan) |
| `xpLiveMinGapSec` | 0..600 | `10` | separacion minima entre dos acreditaciones del mismo clan (las intermedias se juntan en una) |
| `xpLiveGateTickSec` | 5..300 | `30` | cada cuantos segundos cada nodo reevalua la compuerta, publica la XP acreditada esta semana (`/clan nivel`) y decide si toca barrido |
| `xpLiveGateCacheSec` | 5..600 | `60` | cuanto reutiliza una acreditacion la lectura de la compuerta antes de volver a leer `clan_nodes` |
| `xpLiveBatchSize` | 1..100 | `10` | clanes por lote en un barrido (una transaccion por clan) |
| `xpLiveBatchPauseMs` | 0..5000 | `100` | pausa entre lotes (cede el hilo de la base a lo interactivo) |
| `xpLiveFirstSweepSec` | 0..600 | `20` | segundos tras arrancar el nodo antes del primer barrido (+ reparto fijo por nodo de 0 a 59 s) |
| `lideresHookLive` | bool | `false` | `true` = la mision Lideres muestra `mission.desc.LIDERES.gym` (promete puntos por retar a un lider). Activar SOLO cuando Gyms 1.8.3.2 este en los nodos de combate |

**Compuerta**: cada nodo de `xpLiveFullNodes` debe tener fila en `clan_nodes` con version >= `xpLiveMinVersion`. La antiguedad del latido NO cuenta (una fila vieja con 0.1.5 bloquea), una fila ausente bloquea, los nodos de pantalla (lobby, minigames) no cuentan. Si la compuerta se cierra con credito en la semana, el latido de cada nodo FULL apaga `xpLiveEnabled` y escribe `XP_LIVE_AUTO_OFF`.

**Que se acredita al instante**: +`xpPerMission` por mision completada (valor congelado en el libro) y, por miembro ACTUAL que cumple la calificacion, `min(puntos, rankMemberCap)` (solo crece). Clan ACTIVE, semana vigente y OPEN, nunca en la ventana lunes 00:00 hasta que S6 siembra la semana. Un clan fundado despues del ultimo S6 (tiene misiones pero aun no fila `clan_week_clan`) recibe la fila en su primera acreditacion (mismos valores que el cobro de impuesto: division por nivel, `member_snapshot_n` 0); un clan sin misiones de la semana no se toca. **El lunes** (S3) se pagan ranking, racha/rival (multiplicador sobre TODA la base), bono de todas las misiones y la diferencia: `monday = max(0, total - credito_en_vivo)`. Nunca se quita XP por su cuenta; quien se va conserva lo ganado.

Libro: `clan_week_clan.result_json.liveXp = {t, m:{tipo:xp}, p:{uuid:xp}, revoked?}` + una fila `clan_audit` `XP_LIVE` por acreditacion (segundo libro, `t` acumulado). Sin migracion (schema_version 3).

Comandos: `/clanadmin xplive estado | sweep | verificar <semana> | corregir <semana> [confirmar] | revertir <semana> [clan] [confirmar]` (los de escritura son simulacro sin `confirmar`). `revertir` y `corregir` se rechazan mientras haya una semana SEALED (cierre entre S1 y S3). `revertir` exige `xpLiveEnabled=false`, no toca semanas ya cerradas, deja el nivel comprado (el XP baja como mucho hasta el minimo de su nivel y se informa el faltante) y marca el libro `revoked`.

Textos: una clave `K.live` (en `messages_es.json` o `menus_text_es.json`) sustituye a `K` mientras el modo vivo esta efectivo (interruptor Y compuerta). `K` es la variante de cierre (lo que hoy esta en el overlay del dueno). El jar trae `.live` para `view.level_next`, `view.missions_footer`, `error.requirement_not_met.xp`, `help.line.11` y, en menus, `btn.main.xp.slore.0` y `chat.{niveles,misiones}.guia.*`. Clave nueva `view.level_live` (linea de `/clan nivel` con la XP acreditada esta semana, sin E/S en el hilo del servidor; la cifra es la ultima que vio este nodo).

### 3.2 `messages_es.json`

Fusiona `membership_es.json`, `commands_es.json` y `texts_es.json` del jar (ver `messages_es.defaults.json`). Cada clave de tu fichero gana; una clave que no pongas (o borres) usa el texto del jar. Ayuda de `/clan`: `help.line.1`, `help.line.2`... hasta la primera que falte; anade `help.line.8` para mas lineas, deja una vacia para ocultarla.
- Marcadores en vivo disponibles en cualquier texto (siguen a `/clanadmin config`): `{ttl_invitacion}`, `{max_oficiales}`, `{espera_disolucion}`, `{tiempo_inactivo}`, `{tiempo_oficial}`, `{ventana_reclamo}`, `{semanas_gratis}` (`founderTaxFreeWeeks`), `{nivel_max}` (largo de `levelSlots`), `{segundos}` (`confirmSeconds`), `{meta_ptc}`, `{min_tipos}` (en palabra: "dos"), `{por_tipo}` (`personalGoal*`), `{moneda}` (clave `currency.name`), `{max_claims}` (ajuste `claimsMaxPerOwner`), `{cierre}` y `{reset}` (claves `week.close_when` y `week.reset_when`; son TEXTO, el calendario real no cambia).
- Vista previa: `/clanadmin mensajes <clave>` muestra la plantilla y como se ve (los marcadores del codigo salen como `<nombre>`, los en vivo con su valor real). `/clanadmin mensajes faltantes` lista las claves del jar que faltan en el catalogo activo y las que perdieron o cambiaron un marcador.
- Ajuste nuevo `confirmSeconds` (defecto 30, 5..300): validez de las confirmaciones escritas de `/clan disolver` y `/clan transferir`.

Familias de claves nuevas (todas en `texts_es.json` del jar, copia las que quieras cambiar de `messages_es.defaults.json`):

| Prefijo | Que controla | Marcadores |
|---|---|---|
| `week.*`, `admin.week_failed_alert` | Anuncios semanales (parcial, recordatorio de meta, impuesto, hora feliz, recta final), resumen semanal guardado como aviso, anuncio de ganadores, alerta de cierre fallido | `{cierre}` `{reset}` `{tiempo}` `{meta_ptc}` `{min_tipos}` `{por_tipo}` `{banco}` `{impuesto}` `{mult}` `{hora}` `{clan}` `{hechas}` `{total}` `{puesto}` `{rival}` `{puntos}` `{semana}` `{paso}` `{minutos}` |
| `division.bronze/silver/gold/global` | Nombre de division en chat, anuncios y placeholders (una sola fuente; ya no sale `gold` en ingles) | |
| `duration.unit.d/h/min/s`, `duration.announce.days`, `unit.<day|hour|minute|second>.one/other`, `num.word.N` | Palabras de las duraciones ("3 d 4 h", "5 minutos", "2 dias") y numeros en palabras | |
| `ph.*` | Palabras de los placeholders pb4 (rol, estado, estado de impuesto, reclutamiento, estado del nodo, Si/No, MAX, "hace N min", cuenta atras `{d}d {h}h {m}m`, barra `ph.bar.full/empty/width`, separador de miles `ph.thousands_sep`). Sin I/O: leen el catalogo ya cargado | `{n}` `{d}` `{h}` `{m}` |
| `error.invalid_tag.*`, `error.invalid_name.*`, `error.bad_word.tag/name`, `error.cooldown.tag`, `error.conflict.tag_changed`, `error.state_forbids.tag_*`, `error.no_permission.tag_leader` | Frases de error de tag/nombre/lema (antes el jugador solo veia el mensaje generico) | `{min}` `{max}` `{valor}` `{tiempo}` |
| `tag.lock.level/rank/both`, `tag.rank.2..5`, `tag.kind.*` | Razon de bloqueo de un elemento del tag, nombres de rango y de tipo | `{nivel}` `{rango}` |
| `prize.kind.<TIPO>`, `prize.state.<estado>` | Etiquetas de `/clan premios` (defecto = lo que se veia antes, p. ej. "Rank 1", "pending"; cambialas a gusto) | |
| `click.accept/admit/request`, `value.none`, `claim.default_label`, `claim.label_max`, `dimension.<id>` | Comandos sugeridos al hacer clic, guion de "sin valor", nombre por defecto y largo maximo de un claim compartido, nombre de dimension (p. ej. `dimension.minecraft:overworld`; sin clave se muestra el id) | `{clan}` `{jugador}` `{x}` `{z}` |
| `help.staff.N` | Lineas de `/clan ayuda` que solo ve quien tiene `riskers_clans.admin` (no hay ninguna por defecto) | |

Claves numericas (`notice.max`, `ph.bar.width`, `claim.label_max`): un valor que no sea entero rechaza la recarga.

- Primer caracter del texto = estilo: `!` error, `+` exito, `*` aviso, `~` apagado; sin prefijo = normal. Los colores salen de `_styles` (`"!"`, `"+"`, `"*"`, `"~"`, `"default"`, `"value"`, formato `#RRGGBB`). Defectos = los colores de siempre.
- `{marcador}` se rellena en el codigo (`{tiempo}`, `{clan}`, `{clave}`...). Cambiar los marcadores de una clave da un `AVISO` (la recarga no falla).
- `notice.max` (defecto 250, tope 256): recorte del texto de los avisos guardados.
- Rechazan la recarga: JSON invalido, un valor que no es texto, llaves `{}` desbalanceadas, el signo de seccion, un color de `_styles` mal escrito.
- Los avisos ya guardados (`clan_notices`) conservan su texto; el cambio vale para los nuevos.


### 3.3 `menus.json`

| Clave | Defecto | Nota |
|---|---|---|
| `enabled` | true | false = `/clan` imprime la ayuda |
| `ceremonyModId` | `ceremony` | mod que debe estar cargado |
| `openCommand` | `execute as {player} run ceremony js {script}` | debe contener `{player}` y `{script}` una vez cada uno, sin `;` ni saltos de linea ni otras llaves |
| `scriptPrefix` | `clan_open_` | |
| `menus` | `noClan`, `leader`, `member`, `frozen`, `display` | clave -> id de menu (`[a-z0-9_]{1,48}`) |
| `extra` | vacio | claves abribles con `/clan menu <clave>` |
| `rules` | ver abajo | primera regla que coincide gana |
| `fallback` | `help` | si ninguna regla coincide |

Reglas por defecto (igual que el codigo anterior): no esta en clan -> sin clan; nodo sin escritura -> display; clan congelado -> congelado; lider -> lider; resto -> miembro. Predicados dentro de `"if"` (todos deben cumplirse): `inClan`, `nodeWrites`, `state` (ACTIVE/GRACE/FROZEN/DISBANDED), `role` (LEADER/OFFICER/MEMBER), `minLevel`, `division` (BRONZE/SILVER/GOLD); `state`, `role` y `division` aceptan un nombre o una lista. Ejemplo para un menu de oficiales de nivel 3+:

```json
{"if": {"role": "OFFICER", "minLevel": 3}, "menu": "clan_menu_oficial"}
```

Al recargar, un `AVISO` te dice si falta `config/ceremony/guis/<id>.conf` o `scripts/<prefijo><id>.js` (ese menu caera a `/clan ayuda`). Probar un menu: `/clanadmin menu probar <id|clave> [jugador]`.

### 3.3b Textos de menus (`lang/menus_text_es.json`) y `menus.json` -> `render`

El mod escribe solo `config/ceremony/guis/clan_*.conf` (plantillas del jar + tus textos). Solo con Ceremony cargado. Con `reload` distinto de `none` tambien copia (espejo atomico, solo si cambia) esos 13 .conf a una carpeta SOLO de clanes, `render.reloadDir`, y con `reload=watcher` la re-registracion lee unicamente esa carpeta (con `reload=command` el espejo se escribe pero lo que se lee depende solo de `reloadCommand`; `ceremony js reload` re-ejecutaria todos los scripts): nunca los menus de ArcPhone ni de otros mods (decision del dueño 10-26: «Allow it on edits»).

| Fichero | Quien lo escribe | Nota |
|---|---|---|
| `lang/menus_text_es.json` | tu | overlay: SOLO las claves que cambies (clave -> texto). Participante `menus_text` de `/clanadmin recargar` |
| `lang/menus_text_es.defaults.json` | el mod (se reescribe en cada recarga) | referencia con TODAS las claves y su texto del jar: copia de aqui |

- Texto MiniMessage (solo colores/formato). Las claves `chat.*` son texto plano de los avisos del chat. Misma clave = mismo texto en todos los menus donde sale.
- `{{s:createCost}}` pone un numero de `clan_settings` EN VIVO (se re-renderiza al cambiar el setting): `{{s:createCost|miles}}` = 50.000, `{{s:levelCosts.0}}` = primer valor de una lista. Solo valen los ajustes numericos del nucleo (los que tienen valor por defecto en el jar): `taxPerMember`, `taxBase`, `createCost`, `levelCosts`, `levelXp`, `levelSlots`, `tagChangeCost`, `renameCost`, `rerollCost`, `minDepositSharePct`, `depositMin`, `depositMax`, `depositDailyMax`, `depositCooldownSeconds`, `founderTaxFreeWeeks`, `personalGoalPtc`, `personalGoalMinTypes`, `personalGoalPerType`, `itemRecipientsPerClan`, `itemWeeklyBudget`, `dissolveBankThreshold`, `composerMaxLength` (las listas con `.N`). Los ajustes de membresia como `maxOfficers` SI son numericos pero NO se pueden usar en un texto de menu: `{{s:maxOfficers}}` se rechaza con "no es un numero de clan_settings" (un texto que lo necesite lo escribe el codigo, p. ej. `{max_oficiales}` en los mensajes de chat). Regla del proyecto: no pongas cifras de config a mano en un texto.
- Se rechaza TODA la recarga (se mantiene lo anterior) si: JSON invalido, valor que no es texto, mas de 600 caracteres, signo de seccion o glifo privado, `<click> <hover> <insertion> <key> <lang> <nbt> <score> <selector> <font>` en un texto de menu, `{{t:..}}`, `{{s:..}}` mal escrito o de un ajuste no numerico. Las claves que el jar no conoce solo dan `AVISO`.
- Tus textos nunca pueden anadir acciones: van escapados dentro de una cadena; los comandos de los botones son de la plantilla.
- Texto ya pintado en el pack (titulos, barras) NO se edita aqui.

`menus.json` -> `render` (en caliente):

| Clave | Defecto | Nota |
|---|---|---|
| `enabled` | true | false = el mod no escribe nada |
| `targetDir` | `config/ceremony/guis` | ruta relativa al servidor, sin `..` |
| `ids` | `[]` | vacio = los 13 menus; o una lista de ids |
| `reload` | `watcher` | `watcher` = escribe `scripts/<reloadScript>.js` (Ceremony lo ejecuta una vez, EN EL HILO DEL SERVIDOR: su loadDirectory lee solo los 13 .conf de `reloadDir` una vez por re-render, y solo tras una edicion o `/clanadmin menus render`); `command` = envia `reloadCommand` como consola; `none` = solo escribe los .conf (sin espejo ni script) |
| `reloadScript` | `_clans_autoreload` | |
| `reloadDir` | `config/RiskersClans/ceremony_guis` | carpeta SOLO de `clan_*.conf` (espejo) que lee el script; distinta de `targetDir`, sin contenerla ni estar dentro; relativa al servidor, sin `..`. El script se niega a cargarla si hay un fichero que no sea `clan_*.conf` |
| `reloadCommand` | vacio | solo con `reload=command`; sin `;` `{` `}` ni saltos de linea |

`/clanadmin menus render` fuerza el render y la re-registracion; `/clanadmin recargar` imprime la linea `menus_render: N escritos, M sin cambios, Ceremony: ...`.

### 3.4 `config.json` (cableado del nodo; casi todo en vivo)

`/clanadmin recargar` aplica en este nodo, `/clanadmin recargar todos` en todos. Un valor fuera de rango o una expresion regular rota **rechaza toda la recarga** (`ERROR config.json: ...`) y se mantiene lo anterior. Un fichero antiguo sin los bloques nuevos rige con los defectos (lo de siempre).

En vivo desde esta entrega:

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `nametag.enabled`, `readOnly`, `debug` | | | como antes |
| `sync.pollSeconds` | 5 | >= 1 | cada cuanto se lee la tabla de eventos; el cambio vale desde la **siguiente** pasada |
| `sync.reconcileMinutes` | 5 | >= 1 | |
| `sync.snapshotSeconds` | 60 | >= 5 | |
| `sync.snapshotFile` | true | | tambien de false a true (la tarea siempre existe y no hace nada mientras sea false) |
| `sync.heartbeatSeconds` | 30 | 5..200 | latido del nodo (tambien lee las peticiones de `recargar todos`). Tope 200: un nodo callado 600 s se da por muerto y otro adopta sus operaciones de dinero pendientes |
| `sync.maintenanceFirstSeconds` / `maintenanceEverySeconds` | 120 / 600 | >= 0 / >= 30 | recorte de eventos y auditoria (solo nodos FULL) |
| `sync.autoReloadSeconds` | 0 (apagado) | 0 o >= 30 | si es > 0, el latido recarga este nodo cuando los ficheros del disco cambiaron (incluye `tuning.json`). No hay vigilante de ficheros: se mira una vez cada tantos segundos, en el hilo de BD |
| `courier.enabled` | false | | ahora en vivo, tambien de false a true: el trabajador de premios existe siempre en los nodos FULL y `usable()` lo frena mientras este apagado |
| `courier.perMinute` | 5 | | un envio cada `60/perMinute` s, nunca mas rapido que cada 2 s |
| `courier.sendCommand`, `courier.lpNodePrefix` | | | como antes |
| `courier.parse.sentPattern` | `sent\s+preset\s+\S+\s+to\s+1\s+player` | regex | salida que significa "enviado" |
| `courier.parse.limitPattern` | `\b(limit\|limited\|rate.?limit\|too\s+many\|cooldown)\b` | regex | salida de limite |
| `courier.parse.zeroPlayersPattern` | `to\s+0\s+player` | regex | jugador no conectado |
| `courier.parse.settleMs` | 1500 | 200..10000 | espera a la salida del comando |
| `courier.parse.retryLimitMinuteSeconds` / `retryLimitHourSeconds` / `retryLimitDefaultSeconds` | 90 / 1200 / 3600 | 10..86400 | reintento tras un limite por minuto / por hora / otro |
| `courier.parse.retryNoNodeSeconds` / `retryOfflineSeconds` | 600 / 1800 | 10..86400 | LP no concedio o no ve el nodo / jugador desconectado |
| `permissions.use` / `permissions.admin` | `riskers_clans.use` / `riskers_clans.admin` | `a-z 0-9 . _ -` | nodos de `/clan` y `/clanadmin`; al cambiarlos se reenvia el arbol de comandos a los conectados |
| `permissions.useDefault` | true | | true = todos pueden usar `/clan` salvo denegacion |
| `permissions.adminOpLevel` | 2 | 0..4 | nivel de OP que siempre pasa el chequeo admin |
| `luckperms.defaultContext` | `server=survival` | `clave=valor` (varios con `;`) | contexto de lectura de los rangos de lideres (si `tierGroups` no trae `_context`) |
| `db.pool.maxLifetimeSeconds` | 300 | 30..1800 | se aplica al pool en marcha (Hikari MXBean, sin reconstruirlo) |
| `db.pool.idleTimeoutSeconds` | 120 | 10..(menor que maxLifetime) | |
| `db.pool.connectionTimeoutMs` / `validationTimeoutMs` | 5000 / 3000 | 1000..60000 / 500..(menor que connection) | |
| `db.pool.txRetries` | 3 | 1..10 | intentos de una transaccion que choca con un deadlock |
| `node.bootRetrySeconds` | 15 | 5..300 | reintento cuando la BD esta caida al arrancar |
| `node.stopWaitSeconds` | 8 | 1..20 | espera maxima al apagar por el trabajo en cola (la BD recibe 5 s mas). El CLAUDE.md antiguo decia 3 s: es 8 + 5 |

Sigue pidiendo reinicio (`IGNORADO ...` en el informe): `nodeMode`, `nodeId`, `timezone`, `economy.*`, `missions.enabled`, `redis.*` y el resto de `db.*` (host, puerto, usuario, clave, TLS, tamano del pool, `keepaliveTime`).

### 3.4 `tag_catalog.json` (look, efectos, escalera de rangos)

Campos nuevos, todos opcionales. Tras cambiar el look: `/clanadmin recargar` y despues **`/clanadmin tag rerender`** (los renders guardados en la BD solo se rehacen en la siguiente pasada de tiers, cada 10 min; `rerender` la fuerza ahora, solo hace algo en un nodo con LuckPerms: Survival; los clanes congelados o por defecto se actualizan solos en el siguiente snapshot).

| Campo | Defecto | Validacion | Nota |
|---|---|---|---|
| item `name` | el id | texto <= 40, sin signo de seccion | lo que imprime `/clan tag desbloqueos` y `%riskers_clans:tag_item_name <tipo> <id>%` |
| item `lore` | vacio | texto <= 160 | `%riskers_clans:tag_item_lore <tipo> <id>%` |
| item `category` | vacio | `a-z0-9_` <= 24 | `%riskers_clans:tag_item_category <tipo> <id>%` |
| `render.frozenColor` | `#888888` | `#RRGGBB` | gris del clan congelado, del tag por defecto, del render de emergencia y distancia minima del control de contraste |
| `render.fallbackBracket` | `[\|]` | `izq\|der`, 2 caracteres por lado | corchete del render de emergencia y del corchete `square` si falta en el catalogo |
| `render.emojiTint` | `#ffffff` | `#RRGGBB` | tinte del emoji en chat y tab; el compositor de apodos reconoce el mismo valor |
| `render.glyphMin` / `glyphMax` | `E600` / `E67F` | hex dentro de `E000-F8FF`, min <= max | rango que acepta un emoji del catalogo (el compositor siempre reconoce todo `E000-F8FF`) |
| `render.legacyMaxLength` | 48 | 16..256 | limite del tab de TAB; los degradados se comprimen para caber |
| `render.contrast` | `0.10`, `0.90`, `48` | `0 <= minLuminance < maxLuminance <= 1`; distancia 0..442 | legibilidad de colores propios (hex/degradado de jugadores); los del catalogo no se comprueban |
| `render.surfaces` | todo vacio, `sp` = un espacio | prefijo/sufijo <= 16 caracteres, sin signo de seccion | por superficie (`chat`, `tab`, `nametag`, `plain`) en los **placeholders** `tag_*`; `sp` es el espacio de `tag_chat sp` |
| efecto `stops` | fuego/hielo/arcoiris del codigo | 2..7 colores `#RRGGBB` | un efecto con `stops` no necesita jar (cualquier id nuevo del catalogo) |
| efecto `mode` | `static` (`lighten-mid` en `shine`) | `static`, `lighten-mid`, `palette` | `lighten-mid` aclara el centro del color del clan; `static` y `palette` pintan con los `stops` (`palette` es un alias para los efectos que anima TAB) |
| efecto `lighten` | 0.55 | 0..1 | solo con `lighten-mid` |
| `rankTiers` | los 7 rangos | orden estable por escalon | **la escalera de rangos sale de aqui**: el rango mas alto del jugador gana; un rango nuevo se anade al fichero y a `clan_settings.tierGroups` sin jar (a igual escalon manda el de despues) |

| `aliases` (0.1.2) | los del jar (`TagInput.DEFAULTS`: rojo, azul, dorado, estrella, corazon, redondo, brillo...) | objeto por campo del editor (`color`, `nombre-color`, `emoji`, `borde`, `efecto`), cada uno `{"palabra": "id"}`; valores texto | lo que el jugador puede escribir en vez del id. Las claves se comparan en minusculas y sin tildes, los espacios cuentan como `_`. Lo del fichero se suma a lo del jar y gana si choca. Hot reload. |

Ejemplo de alias: `"aliases": {"color": {"atardecer": "sunset", "fuego": "ember"}, "emoji": {"pokebola": "pokeball"}}`.

Ejemplo (efecto nuevo sin jar): `{"id":"atardecer","type":"static","minLevel":3,"minTier":2,"stops":["#ff5500","#ff00aa","#5500ff"]}`.

No se hizo (ver 8): `defaults`, `levelTiers`, `rankLabels`/`tierLabels`, comando `catalogo diff` para este fichero.

### 3.5 `badwords.json` (detector)

Bloque `matcher`, opcional; los defectos son los umbrales de siempre.

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `minExactLength` | 3 | 2..32 | largo minimo (ya plegado) de una palabra vetada para buscarla como subcadena |
| `minNearLength` | 4 | 2..32 | largo minimo para el casi-acierto |
| `maxEditDistance` | 1 | 0..2 | 0 apaga el rechazo por casi-acierto; el casi-acierto aplica a tags nuevos o cambiados |
| `confusables` | vacio | `{"caracter": "letra o digito"}` | se suma al mapa interno **solo para detectar palabras vetadas**; no cambia las claves unicas (`tag_key`, `name_key`), asi que no re-nombra clanes existentes |
| `tagChars` | vacio | texto sin `< > &`, signo de seccion, espacios ni invisibles | caracteres extra permitidos en tags (se comparan en mayuscula) |
| `nameExtraChars` | vacio | igual | caracteres extra permitidos en nombres |

### 3.6 `mission_pool.json`

Campos nuevos por tipo (todos opcionales, `null`/ausente = defecto):

| Campo | Defecto | Rango | Nota |
|---|---|---|---|
| `label` | nombre del tipo ("Gran meta") | <= 40 | `/clan misiones` y `%riskers_clans:mission_type N%` |
| `description` | vacio = texto `mission.desc.<TIPO>` de messages_es.json (0.1.3) | <= 160 | `%riskers_clans:mission_desc N%` y la linea gris bajo cada mision en `/clan misiones`; `{pts}` = puntos por unidad de la semana |
| `speciality` | regla interna (no GRAN_META, no SALVAJES, no opcional) | true/false | mete o saca el tipo de la rotacion de especialidades; un tipo especialidad no se usa tambien de bono |
| `shinyWeight` / `legendaryWeight` (CAPTURADORES) | 20 / 10 | 1..1000 | multiplicador de eventos de una captura variocolor / legendaria |
| `challengePtc` / `defensePtc` (LIDERES) | 25 / 10 | 0..100000 | PtC del retador y del lider en el hook de Gyms (`MissionApi.gymChallenge`, firma intacta) |
| `pairPerDay` / `pairPerWeek` (DUELISTAS) | 2 / 3 | 0..100 / 0..700 | victorias contadas por pareja; 0 = sin tope; `pairPerDay <= pairPerWeek` |

Bloque `generator` (se aplica a la **proxima** generacion: las misiones ya sembradas de la semana no se regeneran):

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `specialities` | 3 | 1..5 | misiones de especialidad (+1 extra desde `extraMissionFromLevel` de `clan_settings`) |
| `bonusMissions` | 1 | 0..3 | misiones de bono opcionales |
| `activeWindowDays` | 14 | 1..90 | ventana para contar miembros activos |
| `minActive` / `maxActive` | 5 / 20 | 1..1000, min <= max | limites del conteo de activos |
| `scaleDivisor` / `scaleExponent` | 10 / 0.8 | 1..1000 / 0..2 | meta = base x (activos/divisor)^exponente |

Los pesos, PtC de Gyms y topes de pareja se leen del pool inmutable en el hilo del servidor (una lectura volatil y un indice de array, sin I/O, nada por tick).

### 3.7 `announcements.json` (avisos semanales)

Overlay sobre el jar (`announcements.defaults.json` es la referencia, se reescribe en cada recarga). Los objetos se fusionan clave a clave: `{"events": {"fri_tax": {"enabled": false}}}` apaga un aviso sin tocar el resto, y un id nuevo bajo `events` anade uno. (Desviacion respecto al plan: `events` es un **objeto por id**, no una lista, para que se pueda cambiar un aviso sin copiar los demas.)

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `windowSeconds` | 600 | 60..3600 | un aviso sale una vez, hasta tantos segundos despues de su hora |
| `checkSeconds` | 30 | 5..300, como mucho `windowSeconds / 2` | cada cuanto se miran los avisos (el periodo se relee tras cada pasada) |
| `topPerDivision` | 3 | 1..10 | clanes por division en el parcial |
| `happy.enabled` / `happy.style` | true / `light_purple` | | la hora feliz sigue **siempre** al ajuste `happyHourWindows` (sus horas no se pueden desincronizar); aqui solo se apaga o se colorea |
| `events.<id>.enabled` | true | | |
| `events.<id>.kind` | segun id | `partial`, `goal`, `tax`, `final`, `text` | `partial` = top por division; `goal` = recordatorio de meta; `tax` = aviso de impuesto (solo clanes que no llegan); `final` = recta final; `text` = solo `messageKey` |
| `events.<id>.day` / `time` | ver abajo | `MON..SUN` / `HH:MM` | hora de Chile |
| `events.<id>.audience` | segun id | `broadcast`, `clan`, `clan_leaders` (lider y oficiales), `staff` | con `broadcast`/`staff` y un `kind` por clan (`tax`, `final`) se envia un mensaje por clan afectado |
| `events.<id>.messageKey` | vacio | clave de `messages_es.json` | obligatoria en `text`; en los otros anula el texto de siempre. Marcadores: `{tiempo}`, `{clan}`, `{banco}`, `{impuesto}` |
| `events.<id>.style` | segun id | color (`gold`, `red`, ...) o `#RRGGBB` | |

Avisos por defecto: `wed_partial` MIE 20:00 broadcast gold; `fri_goal` VIE 20:00 clan yellow; `fri_tax` VIE 20:02, `sat_tax` SAB 18:00, `sun_tax` DOM 18:00 clan_leaders red; `sun_final` DOM 20:00 clan aqua. Maximo 32 avisos. Cada (semana, id) sale una vez por arranque: mover un aviso a una hora ya pasada esta semana no lo repite hasta la siguiente (el informe de recarga lo recuerda). No hay campo `sound` (el Notifier solo manda texto).

### 3.8 `tuning.json` (numeros de operacion de ESTE nodo)

Overlay (`tuning.defaults.json` es la referencia). Es **por nodo** (cada nodo tiene su fichero; no entra en el hash de configuracion que compara `/clanadmin nodos`). Cada periodo se relee tras cada pasada: el cambio vale desde la siguiente. Un valor fuera de rango rechaza la recarga con `ERROR tuning: bloque.clave=valor fuera de rango (min..max)`.

| Clave | Defecto | Rango | Nota |
|---|---|---|---|
| `tier.resolveEverySeconds` / `resolveFirstDelaySeconds` | 600 / 45 | 30..86400 / 0..3600 | cada pasada consulta LuckPerms |
| `dungeons.pollSeconds` / `firstPollSeconds` | 60 / 30 | 0..3600 / 0..3600 | 0.1.4: lectura de `world/data/dawndungeons_profiles.json` (clears por jugador) para la mision Mazmorras; 0 = apagado; la primera lectura solo toma la base |
| `bank.recoveryEverySeconds` / `recoveryFirstSeconds` | 60 / 20 | 10..3600 / 0..3600 | conciliacion de operaciones de dinero pendientes |
| `missions.flushSeconds` | 5 | 2..60 | |
| `missions.progressCoalesceSeconds` | 30 | 5..600 | |
| `missions.releasePendingSeconds` | 40 | 10..600, mayor que `flushSeconds` | |
| `missions.maxBatchDedup` | 5000 | 100..50000 | |
| `missions.giveUpAfter` | 12 | 3..100 | tras tantos intentos fallidos el lote se descarta (se pierden esos puntos; queda en el log) |
| `retention.eventsHours` | 24 | 1..720 | nunca menos de 3 periodos de `sync.pollSeconds` |
| `retention.auditDays` | 365 | 30..3650 | |
| `prizes.leaseSeconds` / `sweepEverySeconds` / `bootSweepSeconds` | 90 / 600 / 5 | 30..3600 / 60..86400 / 0..600 | |
| `week.tickSeconds` / `firstTickSeconds` | 60 / 20 | 10..600 / 0..3600 | tope 600 de `tickSeconds`: la pausa de impuesto y las vacaciones de fundador acaban 30 min despues del cierre, y el cierre empieza en el primer tick |
| `week.retryAfterFailSeconds` | 300 | 30..86400 | |
| `week.lookbackWeeks` | 8 | 1..52 | |
| `week.leaseTtlSeconds` | 120 | 30..3600 | un solo valor para todos los pasos del cierre |
| `claims.sweepSeconds` | 60 | 10..3600 | |
| `composer.sweepSeconds` | 30 | 5..3600 | |
| `composer.rankRefreshSeconds` | 60 | 10..3600 | revision del rango de pago de los conectados (tag junto al nombre) |
| `composer.bootGraceSeconds` | 300 | 0..86400 | con la BD caida al arrancar el compositor reserva el apodo este tiempo; despues el escritor antiguo de Gyms toma el relevo y el barrido inicial lo corrige al volver la BD |
| `composer.historyDepth` | 3 | 1..10 | cuantas cadenas propias recuerda el compositor por jugador (las que aun puede reemplazar o limpiar) |
| `composer.scrubLoadTimeoutSeconds` | 20 | 1..600 | espera maxima por usuario de Carbon en `composer limpiar` |
| `composer.scrubMaxMinutes` | 30 | 1..1440 | tiempo total maximo de `composer limpiar` |
| `membership.maintenanceEverySeconds` / `maintenanceFirstSeconds` | 600 / 120 | 60..86400 / 0..3600 | |

### 3.9 Recargar todos los nodos

`/clanadmin recargar todos` (solo en un nodo FULL: escribe) guarda una senal en `clan_meta.config_reload` y recarga este nodo al momento. Cada nodo la lee en su siguiente latido (`sync.heartbeatSeconds`, 30 s por defecto), recarga **una sola vez** y deja una fila `config.reload` en la auditoria con el resultado (en un nodo DISPLAY, que no puede escribir, solo queda en el log). Un nodo que arranca despues de la senal no recarga por una senal vieja. Un fichero a medio escribir se rechaza como siempre (la recarga entera falla y se mantiene lo anterior). `/clanadmin nodos` muestra por nodo `config igual` o `config DISTINTA` comparando el hash de los ficheros compartidos con el de este nodo (sin `config.json` ni `tuning.json`, que difieren por diseno).

## 4. Semanticas

- TTL y esperas se estampan al crearse: el cambio vale solo para filas nuevas.
- Los avisos guardados conservan su texto.
- Las claves de `clan_settings` fuera de rango o con tipo malo nunca llegan a la BD.

## 5. Que sigue pidiendo reinicio y por que

- `nodeMode`, `nodeId`: deciden que modulos existen.
- `db.*` (host, puerto, usuario, clave, TLS, tamano del pool, `keepaliveTime`): necesitan un DataSource nuevo. Los numeros de `db.pool` SI son en vivo (3.4).
- `timezone`: define los ids de semana.
- `economy.enabled`, `economy.currency`, `missions.enabled`: dinero real / cableado de modulos (`courier.enabled` ya es en vivo).
- `redis.*`: el suscriptor y sus sockets se arman al arrancar (hacerlo en vivo exige un `Supplier<Redis>` y cerrar sockets en marcha; ver 8). Los periodos `sync.*` y `snapshotFile` ya son en vivo.
- Nombres de comandos Brigadier, claves `pb4`, capacidades de memoria compiladas.

## 6. Nunca configurable a proposito

Numero de hilos, anchos de columna de la BD, longitud de las claves de idempotencia, tamanos de arrays del camino caliente, ids de coronas y el nivel de permiso 4 del puerto de Courier.

## 7. Lista de comprobacion y problemas tipicos

- Edita una copia, `/clanadmin recargar`, mira el informe. Si hay `ERROR`, el nodo sigue con lo anterior.
- `ERROR messages: ...llaves {} desbalanceadas` -> falta un `}` o sobra una `{`.
- `ERROR menus: openCommand necesita {script}...` -> la plantilla perdio un marcador.
- `AVISO messages: placeholders distintos al defecto en <claves>` -> cambiaste o quitaste un `{marcador}`; revisa el texto en el juego.
- Volver atras: borra el fichero del disco; el defecto se reescribe en la siguiente recarga o arranque.

## 8. Pendiente de la lista de cambios (no implementado en esta entrega)

Honestidad: la lista pedia ~12 bloques; esta entrega cierra las bases y los dos que pidio el dueno (todo en config, Ceremony por datos). Falta:

- C1/C2 (hecho en esta entrega, ver 3.2). Lo que NO se movio y por que:
  - `style.notice` (color del aviso de login) y `format.money` (separador del dinero de los anuncios `es-CL`): el aviso de login sigue amarillo fijo y `AnnounceText.money` usa `es-CL`. Los colores de los anuncios semanales (dorado, rojo, rosa...) siguen en el codigo: son estilo, no texto.
  - `prize_kind` / `prize_state` como placeholders: el snapshot no lleva premios, siguen vacios; solo `/clan premios` usa las etiquetas.
  - Sub-claves de `error.locked_tier` (el detalle sigue siendo la frase de bloqueo, el jugador ve el mensaje generico, ahora con `tag.lock.*` editable para `/clan tag desbloqueos`).
  - `cfg.invalid`, `cfg.unreadable`, `cfg.ignored_restart`: son las lineas `OK/AVISO/IGNORADO/ERROR` del informe de recarga, las parsea el codigo (`hasErrors`); no se traducen por clave.
  - `{cmd.<id>}` (espera al mapa de alias de C9), `ledger.*`/`job.*`/`week.status.*` de los listados de staff (baja prioridad, ya son nombres de enum) y `admin.sim_*` (no existen en el codigo).
  - Los horarios (dia/hora) de los anuncios y del cierre siguen en `WeekCalendar`/`DefaultWeeklyAnnouncer`: `week.close_when` y `week.reset_when` son solo el TEXTO. Mover los horarios es C7.
- C3 resto y C11: HECHO (ver 3.1). No se hizo, con motivo: `happyHourMinPct`/`happyHourMaxPct` (el 100..300 es el tope de seguridad que aplican las misiones; el valor ya es `happyHourPct`), `createReservationSeconds` (no existe esa constante en el codigo), `composerFormat` (opcional en el plan), y quitar la clase duplicada `MembershipCommands.LocalConfirmations`.
- C4/C5/C6: HECHO (3.4 a 3.6). No se hizo, con motivo:
  - C4 `defaults` (color/corchete/texto por defecto): `white`/`square` son ids que usan los renders guardados y las filas de la BD, y `CLAN` es el texto de la fila por defecto; cambiarlos exige migrar datos.
  - C4 `levelTiers`: duplicaria `levelTags` de `clan_settings` (C3), una sola fuente.
  - C4 `rankLabels`/`tierLabels`: ya existen como `tag.rank.2..5` en `messages_es.json` (C1), una sola fuente.
  - C4 `/clanadmin catalogo diff` para este fichero: el fichero no es overlay (ver 2).
  - C4 `lore` y `category` no se muestran en `/clan tag desbloqueos` (solo `name`); estan disponibles como placeholders para Ceremony.
  - C6 `optional`: el tally de racha/bono (`XpMath.tally`) lee la marca del enum sobre filas ya guardadas; cambiarla a mitad de semana alteraria bonos de semanas en curso. Sigue en el codigo.
  - C6 `generator.extraFromLevel`: ya es `extraMissionFromLevel` en `clan_settings` (C3). `happyHourClampPct` tambien (C3).
  - C6 `pairPerDay`/`pairPerWeek`/pesos viven en la entrada de cada tipo, no en un bloque aparte.
- C7, C9, C10, C12: HECHO (3.4, 3.7 a 3.9) y `Periodic` cableado en todos los temporizadores de periodo fijo. No se hizo, con motivo:
  - C7 `sat_happy`/`sun_happy` como eventos del fichero: salen de `happyHourWindows`, para que las dos fuentes no se desincronicen (solo `happy.enabled/style`). `sound`: el `Notifier` solo manda texto.
  - C9 `commands.aliases`/`commands.disabled`, `permissions` por subcomando: un alias exige reinicio (Brigadier) y los nodos por subcomando pueden dejar fuera a los jugadores; nodos base solamente.
  - C9 `redis.*` en vivo (`reconfigure()`): cerrar sockets de un suscriptor en marcha y garantizar un solo hilo es riesgo sin prueba contra un Redis real; sigue en reinicio.
  - C9 limpieza de `redis.database`, `remoteSnapshotUrl`, `debug`: no cambia nada y daria un AVISO de clave desconocida en los `config.json` ya desplegados.
  - C10 `bank.economyTimeoutSeconds`, `recoverAgeSeconds`, `orphanSilenceSeconds`, `creditRetries`, `refundAttempts`, `retryDelaySeconds`: son reglas de seguridad del dinero (el plazo de 25 s de Impactor se deriva del de 30 s); cambiarlas con operaciones en vuelo puede mover dinero tarde. Siguen en codigo.
  - C10 `week.dbCallTimeoutSeconds`: el plan pedia `leaseTtlSeconds >= dbCallTimeoutSeconds` pero sus propios defectos (120 y 180) lo incumplen; se deja en 180 fijo.
  - C10 `week.closeBatchClans/closePauseMillis/closeSlackSeconds`, `sync.minPollGapMillis/inSyncPollMultiplier`, `db.eventPollLimit/inChunk/loginNoticeLimit`, `caches.*`, `limits.noticeText`, `tier.rankCacheSeconds/joinDebounceSeconds/courierLpTempNodeTtlSeconds`, `redis.*` timeouts, `retention.noticeDays/dedupWeeks/batchMarkerHours`, `prizes.viewLimit`, `claims.labelMax`: DAOs estaticas y constantes de ruta caliente; sin periodo que re-armar, poco valor. Siguen en codigo.
  - C12 senal por fila `RELOAD` en `clan_events` + pista de Redis: habria exigido ampliar el ENUM `kind` (migracion V004, y los nodos con jar viejo leerian un valor desconocido). Se uso `clan_meta.config_reload`, que se lee en el latido sin tocar el esquema.
- F1: `HotState` publica la config y el `Tuning`; el resto de ficheros (mensajes, menus, catalogo, pool de misiones, avisos) siguen en sus referencias volatiles propias, porque cada lector es una clase estatica o un servicio distinto y migrarlos a una sola fachada no cambia el comportamiento (el intercambio ya es atomico por participante y todo o nada por recarga).
- `build_clan_guis.py` leyendo `menus.json` (el generador de Ceremony no se toco: otro agente lo edita) y la asercion en `smoke_regression.ps1`.

## Chat de clan (0.1.6)

`/cc <mensaje>` escribe a tu clan en todos los servidores (survival, survival 2, minigames, lobby). `/cc` a secas y `/clan chat [on|off]` activan o desactivan el **modo chat de clan**: mientras esta activo, todo lo que el jugador escribe en el chat normal va solo al clan. Se apaga solo si el jugador deja de estar en un clan (la proxima vez que escribe: ese mensaje NO se envia ni sale al chat publico, se avisa y lo reescribe). Lo mismo si un admin apaga `chatEnabled` / `chatToggleIntercept` en vivo. La clave Redis guarda el id del clan: al entrar solo se restaura para ese mismo clan, y nunca pisa un `/cc` hecho justo despues de entrar; los borrados (`off`) se reintentan hasta que Redis los confirma. Los mensajes se publican siempre (el publicador tiene su propia conexion) y los que esperan mas de 10 s en cola se descartan avisando al emisor. El modo viaja entre servidores por una clave Redis (`<redis.channel>:chat:toggle:<uuid>`, caduca a las `chatToggleTtlHours`); sin Redis se pierde al reiniciar o cambiar de servidor.

Ajustes (`clan_settings`, calientes, `/clanadmin config`):

| Clave | Defecto | Que hace |
|---|---|---|
| `chatEnabled` | true | Interruptor general (comandos y modo) |
| `chatToggleIntercept` | true | false = el modo no desvia el chat normal (solo `/cc <mensaje>`) |
| `chatMaxLength` | 200 | Maximo de caracteres visibles (8..256), tras quitar codigos |
| `chatCooldownMs` | 1500 | Espera entre mensajes del mismo jugador (0..60000) |
| `chatLogEnabled` | true | Escribe `logs/riskersclans-chat.log` (los mensajes que ORIGINA este nodo) |
| `chatLogMaxKb` / `chatLogKeep` | 5120 / 5 (max 102400 / 20) | Rotacion del log (`.1` .. `.N`) |
| `chatRedisWarnSec` | 120 | Segundos entre avisos "otros servidores podrian no recibirlo" |
| `chatToggleTtlHours` | 168 | Memoria Redis del modo al cambiar de servidor |
| `chatSpyAuto` | true | (0.1.8.2) El staff con `riskers_clans.chat.spy` ve el chat de todos los clanes sin escribir nada (permiso evaluado al entregar cada mensaje). false = vuelve el modo antiguo: cada uno debe activarlo con `/clanadmin espiar` en cada sesion |

Textos (`messages_es.json`, claves `chat.*`): `chat.format` = `&8[&bClan&8] {tag} &f{jugador}&7: &f{mensaje}` y `chat.format.spy` (con `{clan}`). Los colores son `&c` / `&#RRGGBB` (el catalogo no admite el signo de seccion); `{tag}` = el tag del clan tal como sale en la tablist. El rango NO se muestra (regla del dueno: solo como insignia, y la insignia vive en el apodo de Carbon, no aqui). El texto del jugador se inserta literal; sus `&` se quitan salvo con el nodo `permissions.chatFormat`.

`config.json` (arranque): `chat.aliases` (defecto `["cc"]`, se registran al arrancar; `/clan chat` siempre existe), `permissions.chatSpy` (`riskers_clans.chat.spy`, op 2), `permissions.chatFormat` (`riskers_clans.chat.format`, op 4).

Espionaje (0.1.8.2): con `chatSpyAuto` true (defecto) quien tenga el nodo `chatSpy` ve el chat de TODOS los clanes con el nombre del clan delante, en todos los nodos, sin comando; los miembros del clan siguen viendo el formato normal. `/clanadmin espiar [on|off]` pasa a ser un interruptor de sesion para dejar de verlo (y volver a verlo); se pierde al desconectar. Con `chatSpyAuto` false: apagado por defecto y se activa con el comando, por sesion (comportamiento 0.1.8.1).

Privacidad del modo chat (0.1.8.2): ademas del listener `ALLOW_CHAT_MESSAGE`, un mixin en `ServerPlayNetworkHandler.handleDecoratedMessage` (HEAD, prioridad 500, antes de Discord-MC-Chat que usa la prioridad 1000) consume las lineas del modo `/cc` antes de que un puente de Discord las lea. El interruptor en vivo sigue siendo `chatToggleIntercept`/`chatEnabled`. Linea de arranque: `hook temprano INSTALADO ...`; si no aparece, el aviso `el hook temprano (mixin) NO se aplico` indica que solo queda el listener.

Mutes: se usa BanManager (`BmAPI.isMuted(UUID)`, mapa en memoria, sin I/O). BanManager guarda los mutes por backend (H2 local): un mute puesto en survival no se ve en minigames. Carbon tiene sus mutes desactivados.

**IMPORTANTE al desplegar:** Carbon trae `/cc` como alias de `/clearchat` (`config/carbonchat/command-settings.conf`, `carbon:clearchat`). Quitar el alias `cc` de esa lista en cada backend (o poner otro en `chat.aliases`) antes de abrir el chat; si no, dos arboles Brigadier comparten la raiz `cc`.


## Base del clan (0.1.7): `/clan base`, alias `/clan home`

`/clan base` (o `/clan home`) lleva al jugador a la base de su clan; `fijar`, `ver`, `borrar` y `cancelar` son subcomandos (tambien `ir`). La base se guarda en una fila de `clan_meta` (`home:<clanId>`, JSON de menos de 255 caracteres: servidor, dimension, x y z de bloque, yaw, pitch, id y dueno del claim de Flan): SIN migracion de esquema. Se fija solo en un nodo FULL, parado dentro de un claim de Flan del propio jugador o compartido con su clan (`/clan claim compartir`). Si la base esta en OTRO servidor el comando se niega y nombra el servidor (`server.survival` = Origen, `server.survival2` = Utopia en messages_es.json); no hay transferencia entre nodos. Antes de cada teleport (y al terminar la espera) se vuelve a comprobar: claim existente, mismo dueno, punto dentro del claim, dueno sigue siendo lider/oficial (o el claim sigue compartido con el clan), dimension no cerrada (origen y destino), sin combate Cobblemon, punto libre de bloques/lava si el chunk esta cargado. Staff (`riskers_clans.admin`) se salta espera y enfriamiento, no las comprobaciones.

| Clave (`/clanadmin config`) | Defecto | Rango | Que hace |
|---|---|---|---|
| `homeEnabled` | true | true/false | Interruptor general (no se puede fijar ni ir) |
| `homeSetRole` | 1 | 1..2 | Quien fija/borra: 1 = solo el lider, 2 = lider y oficiales |
| `homeWarmupSeconds` | 5 | 0..60 | Espera quieto antes del teleport (0 = inmediato) |
| `homeCooldownSeconds` | 300 | 0..86400 | Enfriamiento por jugador, desde que llega (por nodo, en memoria) |
| `homeMoveToleranceTenths` | 5 | 1..50 | Decimas de bloque que puede moverse durante la espera |
| `homeBlockedDimensions` | minigame:minigame,cobbleroyale:arena,minecraft:areazero,dawndungeons:expeditions | texto | Dimensiones donde no se fija ni se usa la base (ni se sale de ellas con ella) |
| `homeUseGuardBlacklist` | true | true/false | Suma `blockedTeleportDimensions` de `config/cobblegames-essentials-guard.json` (RiskersEssentialsGuard), releido cada `tuning.json home.guardBlacklistSeconds` (30) en el hilo de la BD |

Cancelan la espera: moverse, cambiar de dimension, recibir dano (baja la vida o entra un golpe nuevo), entrar en combate, morir/desconectar o `/clan base cancelar`. Un teleport cancelado o rechazado no inicia el enfriamiento. Textos: claves `home.*`, `error.*.home_*`, `server.*`, `dimension.*` en messages_es.json (lang/commands_es.json). Boton "Base del clan" (cama roja, `clan base`) en `clan_menu_miembro` y `clan_menu_lider` (slot 38; claves `btn.main.home.*` en menus_text_es.json). Auditoria: `home.set`, `home.clear`.


## Tienda de bloques del clan (0.1.8): `/clan tienda`, alias `/clan bloques`

El lider y los oficiales compran bloques de construccion con el banco del clan. El dinero nunca vuelve a una billetera. Los bloques y precios
se LEEN de la tienda de bloques del servidor (`config/skiesguis/guis/<shopSourcePrefix>*.json`): al cambiar un precio alli, cambia aqui en
menos de 1 minuto, sin reinicio. Todo en `clan_settings` (en vivo en todos los nodos con `/clanadmin config`):

| Clave | Defecto | Rango | Que hace |
|---|---|---|---|
| `shopEnabled` | false | true/false | Interruptor de la tienda (apagado = nadie compra) |
| `shopRole` | 2 | 1..2 | 1 = solo el lider, 2 = lider y oficiales |
| `shopPricePct` | 100 | 50..1000 | Precio en % del precio de la tienda del servidor |
| `shopMaxUnits` | 2304 | 1..2304 | Maximo de bloques por compra |
| `shopOfficerDailyMax` | 250000 | 0..1e9 | Tope diario (hora de Chile) por OFICIAL; 0 = sin tope; el lider no tiene |
| `shopClanWeeklyMax` | 400000 | 0..1e9 | Tope semanal de TODO el clan (lider incluido), desde el lunes 00:00 Chile; 0 = sin tope. Limita cuanto banco puede salir en bloques que luego se revenden |
| `shopAnnounceMinCost` | 2000 | 0..1e9 | Coste minimo para avisar la compra a todo el clan |
| `shopSourcePrefix` | tienda_bloques_ | texto | Prefijo de los menus de SkiesGUIs que forman el catalogo |
| `shopAnnounce` | true | true/false | Avisar al clan de cada compra |

Regla del banco: igual que subir de nivel, al menos `minDepositSharePct` de cada compra sale de depositos. Auditoria: `shop.buy` / `shop.refund`.
Textos: `shop.*`, `error.*.shop_*`, `help.line.14`. Solo nodos FULL.

**Rango de lideres no premium (`crackedLeaderRank`, defecto true, dueno 11-15).** Con true, el rango de pago (LuckPerms, `tierGroups`) de un lider con cuenta no premium cuenta para las ventajas del tag del clan igual que el de un lider premium. `/clanadmin config crackedLeaderRank false` = vuelve la regla antigua (lider no premium: solo ruta por nivel); se aplica en el siguiente barrido de rangos (10 min) o cuando entra el lider.
