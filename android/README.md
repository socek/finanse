# Finanse na Androida

Aplikacja na telefon do tej samej bazy co wersja na komputer. Jest napisana w Kotlinie
z Jetpack Compose i ma dołączony własny SQLite. Schemat bazy tworzą te same pliki
migracji z `finanse/migrations`, kopiowane do aplikacji przy każdym buildzie. Dzięki temu
plik bazy można przenosić między telefonem a komputerem w obie strony.

## Funkcje

- portfele z saldami, sumy według walut, portfele z VAT
- lista operacji według dni z wybranych portfeli, z przełączaniem miesięcy i szukaniem
  po opisie, produktach i tagach; przytrzymanie zaznacza operacje (przytrzymanie dnia
  zaznacza cały dzień), a pasek na dole pokazuje ich sumę według walut; zaznaczone
  operacje można usunąć naraz
- produkty: same pozycje rachunków według dni, z filtrem portfeli, kategorii i nazwy,
  sumą zaznaczonych i historią ceny produktu (średnio, najtaniej, najdrożej, zmiana
  od pierwszego zakupu, porównanie sklepów)
- transakcje z wieloma produktami: kategoria, ilość, cena, wartość, stawka VAT, tagi,
  podpowiedzi nazw z historii; duplikowanie transakcji
- przelewy między portfelami, także w różnych walutach
- płatności cykliczne: termin, wyróżnienie zaległych i zbliżających się, płatność
  jednym przyciskiem, pomijanie terminu, zawieszanie i wznawianie; suma wydatków
  i przychodów pod listą; licznik zaległych na pasku nawigacji
- pożyczki udzielone i zaciągnięte, złożone z pozycji: pożyczeń i spłat, z tym, ile zostało
  po każdej z nich; „Pożycz więcej” i „Spłać” (całość albo 25, 50, 75%), w portfelu albo
  poza portfelami; łączenie istniejących transakcji z pożyczką i odłączanie; pole „Pożyczka”
  w formularzu transakcji zapisuje ją jako pozycję istniejącej pożyczki albo zakłada nową
- raport miesięczny w wybranej walucie: przychody, wydatki, bilans, podział na kategorie
  i paski budżetów, bez transakcji pożyczek; przytrzymanie kwoty kopiuje samą liczbę,
  np. `1234,56`
- kategorie: dodawanie, nazwa i miesięczne budżety w każdej walucie zapisywane razem,
  suma budżetów, usuwanie nieużywanych
- zapis kopii bazy do pliku i wczytanie bazy z pliku, np. z komputera, a także kopia
  przy każdym uruchomieniu i przed każdym przywróceniem

Zmiany zapisują się w historii zmian tak samo jak na komputerze, więc widać je potem
w oknie historii aplikacji na komputer.

Szablony płatności cyklicznych, reguły i import wyciągów z CSV ustawia się na komputerze.
Telefon korzysta z nich po przeniesieniu bazy. Kopie na Google Drive wysyła aplikacja na
komputer. W telefonie kopię zapisuje się na Dysku przez *Zapisz kopię bazy do pliku*:
wystarczy wybrać Dysk Google w oknie zapisu.

## Instalacja

Każde wypchnięcie zmian w `android/` uruchamia workflow **Android** w GitHub Actions.
Workflow uruchamia testy, buduje APK i publikuje go jako wydanie `android-latest`
w zakładce *Releases* repozytorium. Na telefonie pobierz `finanse.apk` z tego wydania
i zainstaluj (Android zapyta o zgodę na instalację z przeglądarki).

### Automatyczne aktualizacje przez Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium/releases) (aplikacja spoza Sklepu Play)
sama pilnuje wydań w GitHubie i instaluje nowe wersje. Dodaj w niej adres
`https://github.com/socek/finanse`, w opcjach dodatkowych włącz **Include prereleases**
i zostaw puste filtry. Każdy build ma własne wydanie `android-<numer>` i rosnący
`versionCode`, więc Obtainium rozpoznaje je jako aktualizację. Starsze wydania CI usuwa.

APK jest podpisany kluczem z `app/debug.keystore`, takim samym przy każdym buildzie,
więc nowa wersja instaluje się jako aktualizacja i dane zostają. To klucz do użytku
prywatnego. Przed publikacją w sklepie trzeba go wymienić na własny, trzymany w sekretach.

## Płatności z powiadomień banków

Aplikacja może zbierać powiadomienia o płatnościach z aplikacji ING (Moje ING), IKO
i Revolut. Nic nie dodaje sama: płatności czekają w skrzynce (ikona dzwonka na zakładce
„Operacje” albo ⋮ → *Płatności z powiadomień*). **Dodaj** otwiera formularz transakcji
z kwotą, datą i sklepem. Portfel to ostatnio wybrany dla tej aplikacji i waluty, a kategoria
i nazwa produktu pochodzą z reguł importu z komputera albo z ostatniej transakcji w tym sklepie.
Przy tej samej kwocie zapisanej dzień wcześniej, tego samego dnia lub dzień później formularz
ostrzega o możliwym duplikacie.

W formularzu można **połączyć płatność z transakcją cykliczną**: zapis opłaca ją tak jak
„Zapłać” (portfel i opis z szablonu, kwota z powiadomienia, termin przesuwa się o okres),
więc nie trzeba jej potem płacić osobno. Przełącznik **Do wypełnienia** oznacza transakcję
do uzupełnienia później; na komputerze jest podświetlona w liście i traci znacznik po zapisie.

Pierwsze uruchomienie: w skrzynce wybierz **Włącz dostęp do powiadomień** i włącz „Finanse”.
Na Androidzie 13 i nowszym aplikacja spoza Sklepu Play musi najpierw dostać zgodę na
„ustawienia z ograniczeniami”: *Informacje o aplikacji* → ⋮ → *Zezwól na ustawienia
z ograniczeniami*.

Zapisywane są tylko powiadomienia z kwotą z wybranych aplikacji, w osobnym pliku
`inbox.db`, który nie synchronizuje się z komputerem. Treść odczytują ogólne reguły
(`notifications/PaymentParser.kt`). Gdy jakiś format nie zostanie rozpoznany, wystarczy
przykładowa treść powiadomienia, żeby dopisać regułę.

## Synchronizacja z komputerem

Telefon i komputer wymieniają zmiany przez folder „Finanse – synchronizacja” na Dysku Google,
więc dane można wpisywać na obu urządzeniach równolegle. Konfiguracja i zasady są w głównym
README, w części „Synchronizacja z telefonem”. W skrócie: na komputerze kliknij **Zacznij
z danymi z tego komputera…**, a w telefonie ⋮ → **Baza danych i synchronizacja** →
**Połącz z kontem Google** → **Dołącz i pobierz dane z Dysku**.

Telefon potrzebuje klienta OAuth typu Android w tym samym projekcie Google Cloud co komputer:
pakiet `io.github.socek.finanse`, SHA-1
`82:58:25:58:39:76:06:26:95:04:C5:94:64:19:20:2B:8D:27:14:22`.

Logika synchronizacji jest w `data/Sync.kt` i odpowiada `finanse/sync.py`. Opis tabel
(`finanse/sync_spec.json`) jest wspólny i trafia do aplikacji przy buildzie.

## Przenoszenie danych bez synchronizacji

- **Komputer → telefon:** skopiuj `~/.finanse/finanse.db` na telefon (albo kopię
  z `~/.finanse/backups`), a potem w aplikacji wybierz ⋮ → *Baza danych i kopie* →
  *Wczytaj bazę z pliku*.
- **Telefon → komputer:** w tym samym miejscu wybierz *Zapisz kopię bazy do pliku*,
  przenieś plik na komputer i przywróć go w aplikacji na komputer.

Baza to jeden plik, a nie synchronizacja: przeniesienie zastępuje całą bazę na drugim
urządzeniu. Wpisuj więc dane na jednym urządzeniu naraz.

## Budowanie lokalnie

Potrzebne są JDK 17+ i Android SDK (np. z Android Studio):

```sh
cd android
./gradlew testDebugUnitTest assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Nowa migracja w `finanse/migrations` trafia do aplikacji sama przy następnym buildzie.
Jeśli dodaje kolumny, których używa telefon, trzeba też zaktualizować zapytania
w `app/src/main/java/io/github/socek/finanse/data/Repository.kt`.
