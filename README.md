# Mobile Assistant

Agente tipo terminal para Android: recibe tareas en lenguaje natural y las ejecuta con herramientas
(shell de Android, archivos, búsqueda web, abrir URLs/apps y control de pantalla por accesibilidad),
usando cualquier LLM con API compatible con OpenAI (OpenRouter por defecto con NVIDIA Nemotron gratuito).

- Nunca borra, mueve ni sobrescribe sin confirmación del usuario.
- Tocar botones de comprar/pagar/enviar/borrar en otras apps también pide confirmación.
- Proveedor, modelo y API key configurables por proveedor en Ajustes.
- Se actualiza sola desde los Releases de este repositorio (menú ⋮ > Buscar actualización).

El análisis de ajedrez usa [Stockfish](https://stockfishchess.org) 19 (GPLv3) a máxima fuerza dentro del teléfono
(arm64). Código fuente del motor: https://github.com/official-stockfish/Stockfish/tree/sf_19 — `release.sh` lo descarga
del release oficial y lo incluye en el APK como `libstockfish.so`.

Los APK publicados aquí **no** contienen ninguna API key: configúrala en Ajustes.

## Publicar una versión
```
./release.sh 1.2 "Descripción de los cambios"
```
Debe firmarse con la misma clave que la app instalada (keystore de depuración de la máquina que la compiló),
o Android rechazará la actualización.
