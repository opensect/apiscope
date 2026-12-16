package org.springframework.data.repository;

/**
 * TEST-ONLY stand-in: APIScope core deliberately has no Spring Data
 * dependency and recognises repositories by interface name and generic
 * type arguments. This interface lets graph tests prove that. Never
 * packaged.
 */
public interface Repository<T, ID> {
}
