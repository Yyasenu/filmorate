package ru.yandex.practicum.filmorate.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Repository;
import ru.yandex.practicum.filmorate.exception.NotFoundException;
import ru.yandex.practicum.filmorate.model.Film;
import ru.yandex.practicum.filmorate.model.Genre;
import ru.yandex.practicum.filmorate.model.RatingMpa;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.*;

@Slf4j
@Repository
public class FilmDbStorage implements FilmStorage {
    private final JdbcTemplate jdbcTemplate;

    public FilmDbStorage(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Collection<Film> getAll() {
        String sqlQuery = "SELECT f.*, m.rating_name, g.genre_id, g.genre_name "
                + "FROM films f "
                + "JOIN rating_mpa m ON f.rating_id = m.rating_id "
                + "LEFT JOIN film_genres fg ON fg.film_id = f.film_id "
                + "LEFT JOIN genres g ON g.genre_id = fg.genre_id "
                + "ORDER BY f.film_id, g.genre_id";

        List<Film> films = jdbcTemplate.query(sqlQuery, this::makeFilm);
        return groupFilmsByGenres(films);
    }

    @Override
    public Film create(Film film) {
        Map<String, Object> keys = new SimpleJdbcInsert(this.jdbcTemplate)
                .withTableName("films")
                .usingColumns("film_name", "description", "duration", "release_date", "rating_id")
                .usingGeneratedKeyColumns("film_id")
                .executeAndReturnKeyHolder(Map.of(
                        "film_name", film.getName(),
                        "description", film.getDescription(),
                        "duration", film.getDuration(),
                        "release_date", java.sql.Date.valueOf(film.getReleaseDate()),
                        "rating_id", film.getMpa().getId()
                ))
                .getKeys();
        film.setId((Integer) keys.get("film_id"));
        addGenre((Integer) keys.get("film_id"), film.getGenres());
        return film;
    }

    @Override
    public Film update(Film film) {
        getById(film.getId());
        String sqlQuery = "UPDATE films "
                + "SET film_name = ?, "
                + "description = ?, "
                + "duration = ?, "
                + "release_date = ?, "
                + "rating_id = ? "
                + "WHERE film_id = ?";
        jdbcTemplate.update(sqlQuery, film.getName(), film.getDescription(), film.getDuration(),
                film.getReleaseDate(), film.getMpa().getId(), film.getId());
        addGenre(film.getId(), film.getGenres());
        return getById(film.getId());
    }

    @Override
    public void delete(int filmId) {
        String sqlQuery = "DELETE FROM films WHERE film_id = ?";
        int rowsAffected = jdbcTemplate.update(sqlQuery, filmId);

        if (rowsAffected == 0) {
            throw new NotFoundException("Film with ID = " + filmId + " not found");
        }
    }

    @Override
    public Film getById(Integer filmId) {
        String sqlQuery = "SELECT f.*, m.rating_name, g.genre_id, g.genre_name "
                + "FROM films f "
                + "JOIN rating_mpa m ON f.rating_id = m.rating_id "
                + "LEFT JOIN film_genres fg ON fg.film_id = f.film_id "
                + "LEFT JOIN genres g ON g.genre_id = fg.genre_id "
                + "WHERE f.film_id = ? "
                + "ORDER BY g.genre_id";

        List<Film> films = jdbcTemplate.query(sqlQuery, this::makeFilm, filmId);
        if (films.isEmpty()) {
            throw new NotFoundException("Movie with ID = " + filmId + " not found");
        }
        return groupFilmsByGenres(films).get(0);
    }

    public void addGenre(int filmId, Set<Genre> genres) {
        deleteAllGenresById(filmId);
        if (genres == null || genres.isEmpty()) {
            return;
        }
        String sqlQuery = "INSERT INTO film_genres (film_id, genre_id) "
                + "VALUES (?, ?)";
        List<Genre> genresTable = new ArrayList<>(genres);
        this.jdbcTemplate.batchUpdate(sqlQuery, new BatchPreparedStatementSetter() {
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                ps.setInt(1, filmId);
                ps.setInt(2, genresTable.get(i).getId());
            }

            public int getBatchSize() {
                return genresTable.size();
            }
        });
    }

    private void deleteAllGenresById(int filmId) {
        String sglQuery = "DELETE FROM film_genres WHERE film_id = ?";
        jdbcTemplate.update(sglQuery, filmId);
    }

    public void addLike(int filmId, int userId) {
        String sqlQuery = "INSERT INTO likes (film_id, user_id) "
                + "VALUES (?, ?)";
        jdbcTemplate.update(sqlQuery, filmId, userId);
    }

    public void removeLike(int filmId, int userId) {
        String sqlQuery = "DELETE FROM likes "
                + "WHERE film_id = ? AND user_id = ?";
        jdbcTemplate.update(sqlQuery, filmId, userId);
    }

    public List<Film> getPopular(Integer count) {
        if (count == null || count < 1) {
            count = 10;
        }
        String sqlQuery = "SELECT f.*, m.rating_name, g.genre_id, g.genre_name "
                + "FROM films f "
                + "LEFT JOIN likes l ON l.film_id = f.film_id "
                + "JOIN rating_mpa m ON f.rating_id = m.rating_id "
                + "LEFT JOIN film_genres fg ON fg.film_id = f.film_id "
                + "LEFT JOIN genres g ON g.genre_id = fg.genre_id "
                + "GROUP BY f.film_id, f.film_name, f.description, f.duration, f.release_date, f.rating_id, m.rating_name, g.genre_id, g.genre_name "
                + "ORDER BY COUNT(l.film_id) DESC "
                + "LIMIT ?";
        return jdbcTemplate.query(sqlQuery, this::makeFilm, count);
    }

    private Film makeFilm(ResultSet rs, int rowNum) throws SQLException {
        Film film = createFilmFromResultSet(rs);

        Integer genreId = rs.getInt("genre_id");
        if (!rs.wasNull()) {
            String genreName = rs.getString("genre_name");
            Genre genre = new Genre(genreId, genreName);
            film.addGenre(genre);
        }

        return film;
    }

    private Film createFilmFromResultSet(ResultSet rs) throws SQLException {
        int filmId = rs.getInt("film_id");
        String name = rs.getString("film_name");
        String description = rs.getString("description");
        int duration = rs.getInt("duration");

        LocalDate releaseDate = null;
        Timestamp ts = rs.getTimestamp("release_date");
        if (ts != null) {
            releaseDate = ts.toLocalDateTime().toLocalDate();
        }

        int mpaId = rs.getInt("rating_id");
        String mpaName = rs.getString("rating_name");
        RatingMpa mpa = new RatingMpa(mpaId, mpaName);

        return Film.builder()
                .id(filmId)
                .name(name)
                .description(description)
                .duration(duration)
                .mpa(mpa)
                .releaseDate(releaseDate)
                .genres(new TreeSet<>(Comparator.comparing(Genre::getId)))
                .build();
    }

    private Genre makeGenre(ResultSet rs, int id) throws SQLException {
        int genreId = rs.getInt("genre_id");
        String genreName = rs.getString("genre_name");
        return new Genre(genreId, genreName);
    }

    private List<Film> groupFilmsByGenres(List<Film> films) {
        Map<Integer, Film> filmMap = new LinkedHashMap<>();

        for (Film film : films) {
            Film existingFilm = filmMap.get(film.getId());
            if (existingFilm == null) {
                filmMap.put(film.getId(), film);
            } else {
                existingFilm.getGenres().addAll(film.getGenres());
            }
        }

        return new ArrayList<>(filmMap.values());
    }
}
