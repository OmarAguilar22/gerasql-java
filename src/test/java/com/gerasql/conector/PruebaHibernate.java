package com.gerasql.conector;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Column;
import jakarta.persistence.Lob;
import jakarta.persistence.LockModeType;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Tuple;
import jakarta.persistence.Version;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaDelete;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

// Hibernate, la API Criteria y HikariCP. La ejecuta ConectorCheck, que arranca un servidor de verdad
public class PruebaHibernate {

    public enum Nivel { NORMAL, ORO }

    @Entity(name = "Cliente")
    public static class Cliente {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @Column(nullable = false, unique = true, length = 40) String nombre;
        String ciudad;
        @Enumerated(EnumType.STRING) Nivel nivel = Nivel.NORMAL;
        boolean activo = true;
        LocalDate alta;
        LocalDateTime visita;
        Instant momento;
        UUID clave;
        byte[] foto;
        @Lob String nota;
        @Lob byte[] archivo;
        Double peso;
        @Version int version;
        @OneToMany(mappedBy = "cliente") List<Pedido> pedidos;
        @ManyToMany Set<Etiqueta> etiquetas = new HashSet<>();

        public Cliente() {
        }

        Cliente(String nombre, String ciudad, String alta) {
            this.nombre = nombre;
            this.ciudad = ciudad;
            this.alta = LocalDate.parse(alta);
        }
    }

    @Entity(name = "Pedido")
    public static class Pedido {
        @Id @GeneratedValue(strategy = GenerationType.SEQUENCE) Long id;
        @ManyToOne(optional = false) Cliente cliente;
        @Column(precision = 10, scale = 2) BigDecimal total;
        Integer unidades;

        public Pedido() {
        }

        Pedido(Cliente cliente, String total, Integer unidades) {
            this.cliente = cliente;
            this.total = new BigDecimal(total);
            this.unidades = unidades;
        }
    }

    @Entity(name = "Etiqueta")
    public static class Etiqueta {
        @Id String nombre;

        public Etiqueta() {
        }

        Etiqueta(String nombre) {
            this.nombre = nombre;
        }
    }

    private static SessionFactory fabrica;

    public static void main(String[] args) throws Exception {

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:gerasql://127.0.0.1:" + System.getenv("PUERTO"));
        config.setUsername("admin");
        config.setPassword(System.getenv("CLAVE"));
        config.addDataSourceProperty("huella", System.getenv("HUELLA"));
        config.addDataSourceProperty("claveDeRed", System.getenv("CLAVE_DE_RED"));
        config.setMaximumPoolSize(3);
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");

        try (HikariDataSource origen = new HikariDataSource(config)) {

            abrir(origen, "create");
            guardar();
            criteria();
            cambios();
            fabrica.close();

            // validate compara las tablas con las clases
            abrir(origen, "validate");
            en(em -> {
                Pedido nuevo = new Pedido(em.getReference(Cliente.class, 1L), "1", 1);
                em.persist(nuevo);
                em.flush();
                comprobar(1L, em.createQuery("select count(p) from Pedido p where p.id = " + nuevo.id, Long.class).getSingleResult());
            });
            fabrica.close();

            // update no repite las claves foráneas ni los índices que ya están
            String antes = estructura(origen);
            abrir(origen, "update");
            fabrica.close();
            comprobar(antes, estructura(origen));

            // y añade la columna que falta
            try (java.sql.Connection c = origen.getConnection(); java.sql.Statement s = c.createStatement()) {
                s.execute("ALTER TABLE cliente DROP COLUMN visita");
                s.execute("ALTER SEQUENCE cliente_id_seq RESTART WITH 3000000000");
            }
            abrir(origen, "update");
            Cliente ultimo = new Cliente("Último", null, "2026-04-10");
            ultimo.visita = LocalDateTime.of(2026, 5, 10, 9, 0);
            en(em -> em.persist(ultimo));
            en(em -> {
                comprobar(3000000000L, ultimo.id);
                comprobar(ultimo.visita, em.find(Cliente.class, 3000000000L).visita);
                comprobar(null, em.find(Cliente.class, 1L).visita);
            });
            fabrica.close();

            // Recrea las tablas aunque se apunten unas a otras
            abrir(origen, "create-drop");
            en(em -> comprobar(0L, em.createQuery("select count(c) from Cliente c", Long.class).getSingleResult()));
            fabrica.close();
        }
    }

    private static String estructura(HikariDataSource origen) throws Exception {
        StringBuilder salida = new StringBuilder();
        try (java.sql.Connection c = origen.getConnection(); java.sql.Statement s = c.createStatement()) {
            for (String que : List.of("COLUMNS", "INDEXES", "FOREIGN KEYS", "SEQUENCES")) {
                java.sql.ResultSet r = s.executeQuery("SHOW " + que);
                while (r.next()) {
                    for (int k = 1; k <= r.getMetaData().getColumnCount(); k++) {
                        salida.append(r.getString(k)).append(' ');
                    }
                    salida.append('\n');
                }
            }
        }
        return salida.toString();
    }

    private static void abrir(HikariDataSource origen, String tablas) {
        Configuration c = new Configuration().addAnnotatedClass(Cliente.class).addAnnotatedClass(Pedido.class).addAnnotatedClass(Etiqueta.class);
        c.getProperties().put("hibernate.connection.datasource", origen);
        c.setProperty("hibernate.dialect", "com.gerasql.conector.GeraSQLDialect");
        c.setProperty("hibernate.hbm2ddl.auto", tablas);
        c.setProperty("hibernate.hbm2ddl.halt_on_error", tablas.equals("create") ? "true" : "false");
        c.setProperty("hibernate.show_sql", String.valueOf(System.getenv("VER_SQL") != null));
        fabrica = c.buildSessionFactory();
    }

    private static void en(Consumer<EntityManager> trabajo) {
        EntityManager em = fabrica.createEntityManager();
        try {
            em.getTransaction().begin();
            trabajo.accept(em);
            em.getTransaction().commit();
        } finally {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            em.close();
        }
    }

    private static final Instant MOMENTO = Instant.parse("2026-01-02T03:04:05.123456Z");
    private static final UUID CLAVE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    private static void guardar() {

        en(em -> {
            Etiqueta vip = new Etiqueta("vip");
            Etiqueta web = new Etiqueta("web");
            em.persist(vip);
            em.persist(web);

            Cliente ana = new Cliente("Ana", "León", "2026-01-10");
            ana.visita = LocalDateTime.of(2026, 5, 10, 9, 0);
            ana.momento = MOMENTO;
            ana.clave = CLAVE;
            ana.foto = new byte[]{0, -1};
            ana.archivo = new byte[3000];
            ana.nota = "ñ".repeat(2000);
            ana.peso = 60.5;
            ana.nivel = Nivel.ORO;
            ana.etiquetas.addAll(List.of(vip, web));
            Cliente luis = new Cliente("Luis", null, "2026-02-10");
            luis.etiquetas.add(web);
            Cliente mar = new Cliente("Mar_ia", "León", "2026-03-10");
            mar.activo = false;
            List.of(ana, luis, mar).forEach(em::persist);

            em.persist(new Pedido(ana, "100.50", 1));
            em.persist(new Pedido(ana, "20", 7));
            em.persist(new Pedido(luis, "5", null));
        });

        en(em -> {
            Cliente ana = em.find(Cliente.class, 1L);
            comprobar(LocalDate.of(2026, 1, 10), ana.alta);
            comprobar(LocalDateTime.of(2026, 5, 10, 9, 0), ana.visita);
            comprobar(MOMENTO, ana.momento);
            comprobar(CLAVE, ana.clave);
            comprobar(true, Arrays.equals(new byte[]{0, -1}, ana.foto));
            comprobar(2000, ana.nota.length());
            comprobar(3000, ana.archivo.length);
            comprobar(60.5, ana.peso);
            comprobar(Nivel.ORO, ana.nivel);
            comprobar(2, ana.pedidos.size());
            comprobar(2, ana.etiquetas.size());
        });

        try {
            en(em -> em.persist(new Cliente("Ana", null, "2026-01-01")));
            throw new AssertionError("nombre es único");
        } catch (PersistenceException e) {
            // esperado
        }
    }

    // Los nombres de los clientes que cumplen una condición
    private static void clientes(String esperado, BiFunction<CriteriaBuilder, Root<Cliente>, Predicate> condicion) {
        en(em -> {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<String> q = cb.createQuery(String.class);
            Root<Cliente> c = q.from(Cliente.class);
            q.select(c.get("nombre")).where(condicion.apply(cb, c)).orderBy(cb.asc(c.get("id")));
            comprobar(esperado, String.join(",", em.createQuery(q).getResultList()));
        });
    }

    // Lo que da una expresión para Ana
    private static void valor(Object esperado, BiFunction<CriteriaBuilder, Root<Cliente>, Expression<?>> expresion) {
        en(em -> {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Object> q = cb.createQuery(Object.class);
            Root<Cliente> c = q.from(Cliente.class);
            q.select(expresion.apply(cb, c)).where(cb.equal(c.get("nombre"), "Ana"));
            comprobar(esperado, em.createQuery(q).getSingleResult());
        });
    }

    private static void consulta(String esperado, Function<CriteriaBuilder, CriteriaQuery<Tuple>> crear) {
        en(em -> {
            StringBuilder filas = new StringBuilder();
            for (Tuple fila : em.createQuery(crear.apply(em.getCriteriaBuilder())).getResultList()) {
                filas.append(Arrays.toString(fila.toArray()));
            }
            comprobar(esperado, filas.toString());
        });
    }

    private static void criteria() {

        clientes("Ana,Luis,Mar_ia", (cb, c) -> cb.conjunction());
        clientes("", (cb, c) -> cb.disjunction());
        clientes("Ana", (cb, c) -> cb.and(cb.equal(c.get("ciudad"), "León"), cb.isTrue(c.get("activo"))));
        clientes("Luis,Mar_ia", (cb, c) -> cb.or(cb.isNull(c.get("ciudad")), cb.isFalse(c.get("activo"))));
        clientes("Luis,Mar_ia", (cb, c) -> cb.notEqual(c.get("nivel"), Nivel.ORO));
        clientes("Ana,Luis", (cb, c) -> cb.between(c.get("alta"), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 28)));
        clientes("Ana", (cb, c) -> cb.not(cb.greaterThan(c.get("alta"), LocalDate.of(2026, 2, 1))));
        clientes("Ana,Mar_ia", (cb, c) -> c.get("nombre").in("Ana", "Mar_ia"));
        clientes("Ana,Luis,Mar_ia", (cb, c) -> cb.not(c.get("id").in(List.of())));
        clientes("Ana", (cb, c) -> cb.like(cb.lower(c.get("nombre")), "an%"));
        clientes("Mar_ia", (cb, c) -> cb.like(c.get("nombre"), "%!_%", '!'));
        clientes("Ana,Luis", (cb, c) -> cb.notLike(c.get("nombre"), "M%"));
        clientes("Ana", (cb, c) -> cb.equal(c.get("clave"), CLAVE));
        clientes("Ana", (cb, c) -> cb.equal(c.get("momento"), MOMENTO));
        clientes("Ana,Luis", (cb, c) -> cb.isNotEmpty(c.get("pedidos")));
        clientes("Ana", (cb, c) -> cb.equal(cb.size(c.<List<Pedido>>get("pedidos")), 2));

        valor("Ana-León", (cb, c) -> cb.concat(cb.concat(c.get("nombre"), "-"), c.get("ciudad")));
        valor("ANA", (cb, c) -> cb.upper(c.get("nombre")));
        valor("na", (cb, c) -> cb.substring(c.get("nombre"), 2));
        valor("n", (cb, c) -> cb.substring(c.get("nombre"), 2, 1));
        valor("x", (cb, c) -> cb.trim(cb.literal(" x ")));
        valor("x ", (cb, c) -> cb.trim(CriteriaBuilder.Trimspec.LEADING, cb.literal(" x ")));
        valor(3, (cb, c) -> cb.length(c.get("nombre")));
        valor(2, (cb, c) -> cb.locate(c.get("nombre"), "n"));
        valor("León", (cb, c) -> cb.coalesce(c.get("ciudad"), "nada"));
        valor(true, (cb, c) -> cb.isNull(cb.nullif(c.get("ciudad"), "León")));
        valor("alto", (cb, c) -> cb.selectCase().when(cb.gt(c.get("peso"), 50), "alto").otherwise("bajo"));
        valor("o", (cb, c) -> cb.selectCase(c.get("nivel")).when(Nivel.ORO, "o").otherwise("n"));
        valor(1, (cb, c) -> cb.mod(cb.literal(7), 3));
        valor(5, (cb, c) -> cb.abs(cb.literal(-5)));
        valor(61.5, (cb, c) -> cb.sum(c.get("peso"), 1.0));
        valor(java.sql.Date.class, (cb, c) -> cb.currentDate());
        valor(java.sql.Timestamp.class, (cb, c) -> cb.currentTimestamp());
        valor(LocalDateTime.class, (cb, c) -> cb.localDateTime());

        consulta("[Ana, 2, 120.50, 1][Luis, 1, 5.00, 0]", cb -> {
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            Root<Pedido> p = q.from(Pedido.class);
            Join<Pedido, Cliente> c = p.join("cliente");
            return q.multiselect(c.get("nombre"), cb.count(p), cb.sum(p.get("total")), cb.coalesce(cb.min(p.get("unidades")), 0))
                    .groupBy(c.get("nombre")).having(cb.ge(cb.count(p), 1)).orderBy(cb.desc(cb.sum(p.get("total"))));
        });
        consulta("[Ana, vip][Ana, web][Luis, web][Mar_ia, null]", cb -> {
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            Root<Cliente> c = q.from(Cliente.class);
            Join<Cliente, Etiqueta> e = c.join("etiquetas", JoinType.LEFT);
            return q.multiselect(c.get("nombre"), e.get("nombre")).orderBy(cb.asc(c.get("nombre")), cb.asc(e.get("nombre")));
        });
        consulta("[2]", cb -> {
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            return q.multiselect(cb.countDistinct(q.from(Pedido.class).get("cliente")));
        });
        consulta("[León][null]", cb -> {
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            Root<Cliente> c = q.from(Cliente.class);
            return q.multiselect(c.<String>get("ciudad")).distinct(true).orderBy(cb.desc(c.get("ciudad")));
        });
        consulta("[Ana, Mar_ia]", cb -> {
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            Root<Cliente> a = q.from(Cliente.class);
            Root<Cliente> b = q.from(Cliente.class);
            return q.multiselect(a.get("nombre"), b.get("nombre"))
                    .where(cb.equal(a.get("ciudad"), b.get("ciudad")), cb.lt(a.get("id"), b.get("id")));
        });

        // Subconsultas: relacionada con EXISTS, con IN y para comparar
        for (int forma = 0; forma < 3; forma++) {
            int cual = forma;
            en(em -> {
                CriteriaBuilder cb = em.getCriteriaBuilder();
                CriteriaQuery<Cliente> q = cb.createQuery(Cliente.class);
                Root<Cliente> c = q.from(Cliente.class);
                if (cual == 0) {
                    Subquery<Integer> s = q.subquery(Integer.class);
                    Root<Pedido> p = s.from(Pedido.class);
                    q.where(cb.exists(s.select(cb.literal(1)).where(cb.equal(p.get("cliente"), c), cb.gt(p.get("total"), 50))));
                } else if (cual == 1) {
                    Subquery<Long> s = q.subquery(Long.class);
                    Root<Pedido> p = s.from(Pedido.class);
                    q.where(c.get("id").in(s.select(p.get("cliente").get("id")).where(cb.gt(p.get("total"), 50))));
                } else {
                    Subquery<LocalDate> s = q.subquery(LocalDate.class);
                    Root<Cliente> otro = s.from(Cliente.class);
                    q.where(cb.equal(c.get("alta"), s.select(cb.least(otro.<LocalDate>get("alta")))));
                }
                comprobar("Ana", em.createQuery(q.select(c)).getSingleResult().nombre);
            });
        }

        // Paginación, y traer los pedidos con sus clientes
        en(em -> {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Cliente> q = cb.createQuery(Cliente.class);
            Root<Cliente> c = q.from(Cliente.class);
            q.orderBy(cb.asc(c.get("id")));
            comprobar("Luis", em.createQuery(q).setFirstResult(1).setMaxResults(1).getSingleResult().nombre);
            comprobar(2, em.createQuery(q).setFirstResult(1).getResultList().size());

            CriteriaQuery<Cliente> f = cb.createQuery(Cliente.class);
            Root<Cliente> r = f.from(Cliente.class);
            r.fetch("pedidos", JoinType.LEFT);
            r.fetch("etiquetas", JoinType.LEFT);
            comprobar(3, em.createQuery(f.select(r).distinct(true)).getResultList().size());

            comprobar(4, em.createQuery("select c.nombre from Cliente c union all select e.nombre from Etiqueta e where e.nombre = 'vip'", String.class).getResultList().size());
            comprobar(1, em.createNativeQuery("SELECT nombre FROM Cliente ORDER BY nombre").setMaxResults(1).getResultList().size());
        });
    }

    private static void cambios() {

        en(em -> {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaUpdate<Cliente> u = cb.createCriteriaUpdate(Cliente.class);
            Root<Cliente> c = u.from(Cliente.class);
            u.set(c.<String>get("ciudad"), "Soria").where(cb.isNull(c.get("ciudad")));
            comprobar(1, em.createQuery(u).executeUpdate());

            CriteriaDelete<Pedido> d = cb.createCriteriaDelete(Pedido.class);
            Root<Pedido> p = d.from(Pedido.class);
            d.where(cb.lt(p.get("total"), 10));
            comprobar(1, em.createQuery(d).executeUpdate());

            // Con una subconsulta sobre otra tabla
            CriteriaDelete<Pedido> otro = cb.createCriteriaDelete(Pedido.class);
            Root<Pedido> q = otro.from(Pedido.class);
            Subquery<Integer> s = otro.subquery(Integer.class);
            Root<Cliente> dueno = s.from(Cliente.class);
            otro.where(cb.exists(s.select(cb.literal(1)).where(cb.equal(dueno, q.get("cliente")), cb.equal(dueno.get("nombre"), "nadie"))));
            comprobar(0, em.createQuery(otro).executeUpdate());
        });

        // Bloquear lo que trae otra entidad: genera un JOIN con FOR UPDATE
        en(em -> {
            Long id = em.createQuery("select min(p.id) from Pedido p", Long.class).getSingleResult();
            comprobar(id, em.find(Pedido.class, id, LockModeType.PESSIMISTIC_WRITE).id);
            comprobar(1, em.createQuery("from Pedido p join fetch p.cliente where p.id = :id", Pedido.class).setParameter("id", id)
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().size());
        });

        en(em -> em.find(Cliente.class, 2L).nombre = "Luisa");
        en(em -> {
            comprobar("Luisa", em.find(Cliente.class, 2L, LockModeType.PESSIMISTIC_WRITE).nombre);
            em.remove(em.find(Cliente.class, 2L));
        });

        // Dos que cambian lo mismo: el segundo se entera
        EntityManager uno = fabrica.createEntityManager();
        uno.getTransaction().begin();
        uno.find(Cliente.class, 1L).ciudad = "Ávila";
        en(em -> em.find(Cliente.class, 1L).ciudad = "Soria");
        try {
            uno.flush();
            throw new AssertionError("La versión cambió");
        } catch (OptimisticLockException e) {
            uno.getTransaction().rollback();
        }
        uno.close();

        // Más que un bloque de 50 números de la secuencia
        en(em -> {
            for (int i = 0; i < 120; i++) {
                em.persist(new Pedido(em.getReference(Cliente.class, 1L), "1", i));
            }
        });
        en(em -> comprobar(122L, em.createQuery("select count(distinct p.id) from Pedido p", Long.class).getSingleResult()));
    }

    // esperado puede ser la clase que debe tener
    private static void comprobar(Object esperado, Object recibido) {
        if (!(esperado instanceof Class<?> clase ? clase.isInstance(recibido) : Objects.equals(esperado, recibido))) {
            throw new AssertionError("Se esperaba " + esperado + " y llegó " + recibido);
        }
    }
}
