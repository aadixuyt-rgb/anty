# Hotbar Restore

**Minecraft:** Java Edition 1.21.4  
**Mod loader:** Fabric  
**Java:** 21  
**Author:** Adixu_YT

Hotbar Restore działa zawsze po uruchomieniu klienta. Nie ma GUI, konfiguracji ani przełącznika ON/OFF.

## Działanie

Mod obserwuje wyłącznie akcje ekwipunku typu `SWAP`, w których oba sloty należą do hotbara gracza (indeksy 0–8). Uwzględnia indeks przycisku hotbara przekazany przez vanilla Minecraft, więc działa także z niestandardowymi przypisaniami klawiszy.

Po wykryciu co najmniej czterech potwierdzonych przez serwer zamian w ciągu jednej sekundy mod planuje sekwencję odwracającą permutację i wykonuje ją po jednej zamianie naraz. Każdy krok korzysta ze zwykłej akcji `SWAP` Minecrafta i czeka na aktualizacje serwera dla obu slotów przed wysłaniem następnego.

Mod nie wykonuje kliknięć typu PICKUP/THROW, nie używa kursora do przenoszenia przedmiotów i nie dotyka slotów ekwipunku poza hotbarem.

## Bezpieczeństwo

Przywracanie jest anulowane, gdy:
- serwer nie potwierdzi zamiany lub odeśle inną zawartość;
- upłynie limit oczekiwania na odpowiedź serwera;
- zmieni się aktywny ekran/handler lub połączenie;
- zawartość hotbara przestanie odpowiadać oczekiwanemu stanowi;
- kursor ekwipunku nie jest pusty.

Mod nie może zagwarantować zachowania działania niestandardowych pluginów serwera, które celowo zmieniają lub odrzucają akcje ekwipunku. W takim przypadku bezpieczniej jest przerwać przywracanie.

## Budowanie

Projekt wymaga JDK 21 i Gradle 8.11.1.

Lokalnie:
```bash
gradle build
```

Gotowy mod znajduje się w `build/libs/hotbar-restore-1.0.0.jar`.

## GitHub Actions

Po pushu do `main` lub utworzeniu pull requesta workflow **Build Hotbar Restore** uruchamia `gradle build` i publikuje JAR jako artefakt workflow.

1. Otwórz zakładkę **Actions** repozytorium.
2. Wybierz najnowszy zakończony workflow **Build Hotbar Restore**.
3. W sekcji **Artifacts** pobierz `hotbar-restore-...`.
4. Wypakuj ZIP i umieść JAR w folderze `.minecraft/mods` razem z Fabric API.

## Struktura

```
.
├── .github/workflows/build.yml
├── src/main/java/pl/adixuyt/hotbarrestore/HotbarRestoreClient.java
├── src/main/java/pl/adixuyt/hotbarrestore/HotbarRestoreController.java
├── src/main/java/pl/adixuyt/hotbarrestore/mixin/ClientPlayerInteractionManagerMixin.java
├── src/main/java/pl/adixuyt/hotbarrestore/mixin/ClientPlayNetworkHandlerMixin.java
├── src/main/resources/fabric.mod.json
├── src/main/resources/hotbar_restore.mixins.json
├── build.gradle
├── gradle.properties
└── settings.gradle
```
