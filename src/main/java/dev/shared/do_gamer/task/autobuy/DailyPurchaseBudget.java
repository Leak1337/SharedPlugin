package dev.shared.do_gamer.task.autobuy;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;

import eu.darkbot.api.managers.BackpageAPI;

final class DailyPurchaseBudget {
    private static final Object WRITE_LOCK = new Object();
    private static final Path DIRECTORY = Paths.get("configs", "sharedplugin", "autobuy");

    private final Path ledger;

    DailyPurchaseBudget(Path ledger) {
        this.ledger = ledger;
    }

    static DailyPurchaseBudget forAccount(BackpageAPI backpage) throws IOException {
        URI instance = backpage.getInstanceURI();
        int userId = backpage.getUserId();
        if (instance == null || instance.getHost() == null || userId <= 0) {
            throw new IOException("the current account is unavailable");
        }
        String identity = instance.getHost().toLowerCase(Locale.ROOT) + ":" + userId;
        UUID account = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        return new DailyPurchaseBudget(DIRECTORY.resolve(account + ".properties"));
    }

    boolean sameAccount(DailyPurchaseBudget other) {
        return this.ledger.equals(other.ledger);
    }

    Spending read(LocalDate day) throws IOException {
        Properties record = new Properties();
        try (var input = Files.newInputStream(this.ledger)) {
            record.load(input);
            LocalDate savedDay = LocalDate.parse(record.getProperty("date", ""));
            if (savedDay.isAfter(day)) {
                throw new IOException("the budget date is ahead of the local clock");
            }
            long credits = Long.parseLong(record.getProperty("credits"));
            long uridium = Long.parseLong(record.getProperty("uridium"));
            if (credits < 0 || uridium < 0) {
                throw new IOException("the budget contains negative spending");
            }
            return savedDay.equals(day) ? new Spending(credits, uridium) : Spending.EMPTY;
        } catch (NoSuchFileException e) {
            return Spending.EMPTY;
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw new IOException("the budget record is invalid", e);
        }
    }

    boolean reserve(LocalDate day, String currency, long cost, long limit) throws IOException {
        Path lockFile = this.ledger.resolveSibling(this.ledger.getFileName() + ".lock");
        synchronized (WRITE_LOCK) {
            Files.createDirectories(this.ledger.getParent());
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                Spending spent = this.read(day);
                if (cost > limit - spent.used(currency)) {
                    return false;
                }
                this.write(day, currency, cost, spent);
                return true;
            }
        }
    }

    private void write(LocalDate day, String currency, long cost, Spending spent) throws IOException {
        Properties record = new Properties();
        record.setProperty("date", day.toString());
        record.setProperty("credits", Long.toString(spent.credits + ("credits".equals(currency) ? cost : 0)));
        record.setProperty("uridium", Long.toString(spent.uridium + ("uridium".equals(currency) ? cost : 0)));
        Path pending = Files.createTempFile(this.ledger.getParent(), "budget-", ".tmp");
        try {
            try (var output = Files.newOutputStream(pending)) {
                record.store(output, null);
            }
            Files.move(pending, this.ledger, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    static final class Spending {
        static final Spending EMPTY = new Spending(0, 0);

        private final long credits;
        private final long uridium;

        private Spending(long credits, long uridium) {
            this.credits = credits;
            this.uridium = uridium;
        }

        long used(String currency) {
            return "credits".equals(currency) ? this.credits : this.uridium;
        }
    }
}
