package br.com.mangatracker.identity;

import java.util.List;

/** Supplies the authenticated owner's data to their account export. */
public interface PersonalDataSection {
    String name();
    List<?> exportFor(long accountId);
}
