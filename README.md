# Smart Parking

Εφαρμογή JavaFX για αναζήτηση και κράτηση θέσης στάθμευσης. Ο οδηγός επιλέγει προορισμό και ώρες, βλέπει τις διαθέσιμες θέσεις στον χάρτη και ολοκληρώνει τη ροή με δοκιμαστική πληρωμή.

**Java 25 · JavaFX · Spring Boot · PostgreSQL · MQTT · ONNX**

![Αναζήτηση θέσης κοντά στο Σύνταγμα με χάρτη, επιλογή θέσης και ώρες κράτησης](screenshots/geo-search/01-destination.png)

[Εκκίνηση](#εκκίνηση) · [Δοκιμή κράτησης](#δοκιμή-κράτησης) · [Αρχιτεκτονική](#αρχιτεκτονική) · [API](API.md) · [Ασφάλεια](SECURITY.md)

## Τι μπορείς να δοκιμάσεις

- **Αναζήτηση στον χάρτη.** Βρες parking κοντά σε προορισμό ή στην τοποθεσία σου. Το υπόβαθρο χάρτη για Αθήνα και Θεσσαλονίκη περιλαμβάνεται στην εφαρμογή.
- **Κράτηση για συγκεκριμένες ώρες.** Η προσωρινή δέσμευση προστατεύει τη θέση κατά το checkout. Αν τη δεσμεύσει άλλος οδηγός, η φόρμα διατηρεί τις ώρες και προσφέρει επιλογή άλλης θέσης.
- **Ενημέρωση πληρότητας.** Το MQTT μεταφέρει συμβάντα κατάληψης θέσης. Η εφαρμογή δείχνει την τελευταία μέτρηση χωριστά από τη διαθεσιμότητα για κράτηση. Με πλήρη πρόσφατη κάλυψη μπορεί να εμφανίσει πειραματική πρόβλεψη 30 λεπτών.
- **Στάθμευση στον δρόμο.** Οι ενδεικτικές ζώνες δείχνουν αν το ωράριο επιτρέπει στάθμευση κατά την επιλεγμένη άφιξη.

Η εφαρμογή προορίζεται για τοπική επίδειξη. Η πληρωμή των **2,00 €** προσομοιώνεται και οι ζώνες δρόμου χρησιμοποιούν ενδεικτικούς κανόνες.

## Εκκίνηση

Χρειάζεσαι Windows PowerShell, **JDK 25** στο `PATH` και ενεργό Docker Engine με **Compose V2 2.24.4+**. Ο Maven Wrapper κατεβάζει το Maven και τις εξαρτήσεις στην πρώτη εκκίνηση.

Άνοιξε PowerShell στον φάκελο του έργου και εκτέλεσε τις εντολές στην ίδια συνεδρία. Το script εκκίνησης επιλέγει ελεύθερες τοπικές θύρες και περνά τις διευθύνσεις των υπηρεσιών στο JavaFX.

~~~powershell
java -version
docker --context default info --format '{{.ServerVersion}}'

.\scripts\init-local-env.ps1
.\mvnw.cmd -B -ntp -DskipTests package
.\scripts\start-iot-demo.ps1 -ProjectName smart-parking-demo
.\mvnw.cmd -pl desktop javafx:run
~~~

Το `init-local-env.ps1` δημιουργεί τοπικά τυχαίους κωδικούς για τις τέσσερις βάσεις. Η εκτέλεση του demo χρησιμοποιεί το `compose.demo.yaml` μαζί με το βασικό Compose.

Για να σταματήσεις το demo, κλείσε το JavaFX και τρέξε την παρακάτω εντολή. Τα δεδομένα του demo διατηρούνται στους τόμους του Compose.

~~~powershell
docker --context default compose -p smart-parking-demo -f compose.yaml -f compose.demo.yaml stop
~~~

## Δοκιμή κράτησης

1. Δημιούργησε έναν δοκιμαστικό λογαριασμό στο JavaFX.
2. Όρισε μελλοντική ημερομηνία και ώρες στην **Αναζήτηση**. Επίλεξε προορισμό κοντά στο Σύνταγμα, το parking **Syntagma** και τη θέση **A-01**.
3. Πάτησε **Συνέχεια στην κράτηση** → **Προσωρινή δέσμευση** → **Συνέχεια στην πληρωμή** → **Επιτυχής πληρωμή**.
4. Έλεγξε την επιβεβαίωση στις **Κρατήσεις μου**.

| Σύγκρουση κράτησης | Επιβεβαίωση |
| --- | --- |
| ![Η φόρμα διατηρεί τις ώρες και προσφέρει αλλαγή ώρας ή θέσης](screenshots/geo-search/04-conflict.png) | ![Επιβεβαιωμένη κράτηση με θέση και χρονικό διάστημα](screenshots/geo-search/03-confirmed.png) |

[Οδηγός για σύγκρουση δύο χρηστών, πληρότητα MQTT και δοκιμές](docs/demo.md)

## Αρχιτεκτονική

Το `desktop` είναι ο πελάτης JavaFX. Το Docker Compose εκκινεί επτά υπηρεσίες Spring Boot, τέσσερις βάσεις PostgreSQL και τον broker Mosquitto. Το Flyway εφαρμόζει τις μεταναστεύσεις στις υπηρεσίες που χρειάζονται βάση.

~~~mermaid
flowchart LR
    Desktop["JavaFX desktop"] --> Auth["Auth"]
    Desktop --> Parking["Parking"]
    Desktop --> Booking["Booking"]
    Desktop --> Recommendation["Recommendation"]
    Desktop --> Occupancy["Occupancy"]
    Desktop --> Forecast["Forecast"]

    Recommendation --> Parking
    Recommendation --> Booking
    Recommendation --> Occupancy
    Booking --> Auth
    Booking --> Parking
    Booking --> Payment["Payment"]
    Simulator["IoT simulator"] --> MQTT["Mosquitto"]
    MQTT --> Occupancy

    Auth --> AuthDB[("Auth DB")]
    Booking --> BookingDB[("Booking DB")]
    Payment --> PaymentDB[("Payment DB")]
    Occupancy --> OccupancyDB[("Occupancy DB")]
~~~

| Module | Ευθύνη |
| --- | --- |
| `auth-service` | Εγγραφή, σύνδεση και συνεδρίες οδηγών |
| `parking-service` | Κατάλογος χώρων, θέσεων και ενδεικτικών ζωνών δρόμου |
| `backend` | Booking Service με προσωρινή δέσμευση, έλεγχο επικαλύψεων και ιστορικό κρατήσεων |
| `payment-service` | Καταγραφή αποτελέσματος δοκιμαστικής πληρωμής |
| `occupancy-service` | Λήψη συμβάντων MQTT, τρέχουσα κατάσταση, ιστορικό και εξαγωγή CSV |
| `forecast-service` | Πρόβλεψη πληρότητας με μοντέλο ONNX |
| `recommendation-service` | Αναζήτηση με βάση σημείο, ώρες και διαθεσιμότητα |
| `desktop` | Χάρτης, φόρμα κράτησης, checkout και κρατήσεις οδηγού |

## Τεκμηρίωση

- [Οδηγός επίδειξης και δοκιμών](docs/demo.md)
- [Συμβόλαια HTTP, συμβάντα MQTT και παραδείγματα](API.md)
- [Όρια εμπιστοσύνης και προφίλ MQTT με ταυτοποίηση](SECURITY.md)
- [Notebook εκπαίδευσης του μοντέλου](ml/parking-forecast.ipynb)
- [Προέλευση και άδεια δεδομένων χαρτών](desktop/src/main/resources/dev/smartparking/desktop/maps/LICENSE.md)
