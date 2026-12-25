# Hands-On Vinery (Fabric 1.20.1)

## Instalar
Coloque em `mods/` (cliente e, em multiplayer, também no servidor):
- handsonvinery-0.1.0.jar
- Fabric Loader 0.16.10+ e Fabric API 0.92.12+1.20.1
- [Let's Do] Vinery 1.4.41 (exatamente esta versão)
- Architectury API 9.x

## Usar
Clique direito no barril ou na prensa (sem Shift). Esquerdo insere 1, direito retira,
scroll/1-9 troca a hotbar, Esc sai. Na prensa, segure o botão esquerdo na manivela e gire.
Shift + clique mantém o comportamento nativo do Vinery.

## Compilar
JDK 17: `./gradlew build` → `build/libs/`

## Dados do Vinery 1.4.41 usados
Barril: slots 0 suco, 1-3 ingredientes, 4 garrafa, 5 saída; NBT FluidLevel, JuiceType, FermentationTime (crescente).
Prensa: slots 0 fruta, 1 mosto, 2 garrafa, 3 saída; NBT apple_press.progress1/2 (+1 por tick do BlockEntity).
