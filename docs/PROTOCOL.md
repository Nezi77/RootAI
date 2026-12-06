# JSON-RPC 2.0 (NDJSON: одно сообщение = одна строка), транспорт: UDS `@rootai.<appUid>` (абстрактный сокет) или stdio.
Доступ по сокету: только peer UID == UID приложения (или 0), проверка через SO_PEERCRED.

## Запросы клиент -> демон
| метод | params | result |
|---|---|---|
| ping | – | {pong} |
| hello | – | {version, euid, root} |
| config.set | {provider, key, model, base, sanitize} | {ok} (ключ только в RAM демона) |
| agent.send | {text} | {ok}; дальше поток agent.event |
| agent.confirm | {id, approve} | {ok} |
| agent.cancel / agent.reset | – | {ok} |
| agent.prompt | – | {text} (System Prompt) |
| sys.snapshot | – | {ok, text: JSON-строка со снимком} |
| tool.call | {name, args, confirmed?} | {ok, text}; запись без confirmed -> error -32001 |
| backup.list | – | [ {id, ts, kind, target, data} ] |
| backup.rollback | {id} | {ok, text} |

## Уведомления демон -> клиент: `agent.event`, params.t:
stage{text} · text{text} · tool{id,name,summary,risk(low|medium|high),status(pending|running|done|error|denied),output} · confirm{id,name,summary,risk} · error{text} · done

## Ошибки
-32601 нет метода · -32602 параметры · -32001 нужно подтверждение · -32004 нет ожидающего подтверждения · -32000 ошибка инструмента
