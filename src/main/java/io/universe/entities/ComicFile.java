package io.universe.entities;

import io.quarkus.data.hibernate.ManagedEntity;
import io.quarkus.data.hibernate.ManagedRepository;
import jakarta.data.repository.Query;
import jakarta.persistence.Entity;

import java.util.List;

@Entity
public class ComicFile extends ManagedEntity {
    public String path;
    public FileType fileType;
    public Boolean unsorted;
    public Boolean toWebP;

    public enum FileType {
        CBR,CBZ,CB7
    }

    public interface ComicFileRepo extends ManagedRepository<ComicFile> {

        @Query("where fileType != CBZ")
        List<ComicFile> getNonCBZs();

        @Query("where fileType = CBZ")
        List<ComicFile> getCBZs();
    }
}