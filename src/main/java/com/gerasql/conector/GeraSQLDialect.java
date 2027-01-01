package com.gerasql.conector;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.TypeContributions;
import org.hibernate.boot.model.relational.SqlStringGenerationContext;
import org.hibernate.dialect.DatabaseVersion;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.DmlTargetColumnQualifierSupport;
import org.hibernate.dialect.function.CommonFunctionFactory;
import org.hibernate.dialect.identity.IdentityColumnSupport;
import org.hibernate.dialect.identity.IdentityColumnSupportImpl;
import org.hibernate.dialect.pagination.LimitHandler;
import org.hibernate.dialect.pagination.LimitOffsetLimitHandler;
import org.hibernate.dialect.sequence.SequenceSupport;
import org.hibernate.dialect.unique.AlterTableUniqueDelegate;
import org.hibernate.dialect.unique.UniqueDelegate;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.mapping.UniqueKey;
import org.hibernate.query.sqm.TrimSpec;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.sql.ast.SqlAstTranslator;
import org.hibernate.sql.ast.SqlAstTranslatorFactory;
import org.hibernate.sql.ast.spi.SqlAppender;
import org.hibernate.sql.ast.spi.StandardSqlAstTranslator;
import org.hibernate.sql.ast.spi.StandardSqlAstTranslatorFactory;
import org.hibernate.sql.ast.tree.Statement;
import org.hibernate.sql.ast.tree.select.QueryPart;
import org.hibernate.sql.exec.spi.JdbcOperation;
import org.hibernate.tool.schema.extract.internal.SequenceInformationExtractorLegacyImpl;
import org.hibernate.tool.schema.extract.spi.SequenceInformationExtractor;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.StandardBasicTypes;
import org.hibernate.type.descriptor.jdbc.JdbcType;
import org.hibernate.type.descriptor.jdbc.TimestampUtcAsOffsetDateTimeJdbcType;
import org.hibernate.type.descriptor.jdbc.UUIDJdbcType;
import org.hibernate.type.descriptor.jdbc.VarbinaryJdbcType;
import org.hibernate.type.descriptor.jdbc.VarcharJdbcType;
import org.hibernate.type.descriptor.jdbc.spi.JdbcTypeRegistry;
import org.hibernate.type.descriptor.sql.internal.DdlTypeImpl;
import org.hibernate.type.descriptor.sql.spi.DdlTypeRegistry;

import java.util.stream.Collectors;

// Dialecto de Hibernate 6 y 7. Solo se carga si el programa usa Hibernate
public class GeraSQLDialect extends Dialect {

    public GeraSQLDialect() {
        super(DatabaseVersion.make(1));
    }

    public GeraSQLDialect(DialectResolutionInfo info) {
        this();
    }

    @Override
    protected String columnType(int tipo) {
        return switch (tipo) {
            // No hay enteros de 64 bits: un Long que no cabe en INT falla al guardarse
            case SqlTypes.TINYINT, SqlTypes.SMALLINT, SqlTypes.INTEGER, SqlTypes.BIGINT -> "int";
            case SqlTypes.BIT, SqlTypes.BOOLEAN -> "bool";
            case SqlTypes.FLOAT, SqlTypes.REAL, SqlTypes.DOUBLE -> "float";
            case SqlTypes.NUMERIC, SqlTypes.DECIMAL -> "decimal($p,$s)";
            case SqlTypes.CHAR, SqlTypes.VARCHAR, SqlTypes.NCHAR, SqlTypes.NVARCHAR -> "varchar($l)";
            case SqlTypes.CLOB, SqlTypes.NCLOB, SqlTypes.LONG32VARCHAR, SqlTypes.LONG32NVARCHAR -> "text";
            case SqlTypes.BINARY, SqlTypes.VARBINARY, SqlTypes.LONG32VARBINARY, SqlTypes.BLOB -> "blob";
            case SqlTypes.DATE -> "date";
            case SqlTypes.TIMESTAMP -> "timestamp";
            case SqlTypes.TIMESTAMP_UTC, SqlTypes.TIMESTAMP_WITH_TIMEZONE -> "timestamptz";
            default -> super.columnType(tipo);
        };
    }

    // Los que Hibernate no pide a columnType
    @Override
    protected void registerColumnTypes(TypeContributions tipos, ServiceRegistry registro) {

        super.registerColumnTypes(tipos, registro);

        DdlTypeRegistry columnas = tipos.getTypeConfiguration().getDdlTypeRegistry();
        columnas.addDescriptor(new DdlTypeImpl(SqlTypes.UUID, "uuid", this));
        columnas.addDescriptor(new DdlTypeImpl(SqlTypes.JSON, "json", this));
    }

    @Override
    public void contributeTypes(TypeContributions tipos, ServiceRegistry registro) {
        super.contributeTypes(tipos, registro);
        tipos.contributeJdbcType(UUIDJdbcType.INSTANCE);

        // @Lob se lee y se escribe como un texto o unos bytes normales, en una columna TEXT o BLOB
        JdbcTypeRegistry valores = tipos.getTypeConfiguration().getJdbcTypeRegistry();
        JdbcType texto = new VarcharJdbcType() {
            @Override
            public int getDdlTypeCode() {
                return SqlTypes.CLOB;
            }
        };
        valores.addDescriptor(SqlTypes.CLOB, texto);
        valores.addDescriptor(SqlTypes.NCLOB, texto);
        valores.addDescriptor(SqlTypes.BLOB, VarbinaryJdbcType.INSTANCE);

        // Con su zona: sin ella, el servidor los leería en la de la conexión
        tipos.contributeJdbcType(TimestampUtcAsOffsetDateTimeJdbcType.INSTANCE);
    }

    @Override
    public void initializeFunctionRegistry(FunctionContributions contribuciones) {
        super.initializeFunctionRegistry(contribuciones);
        new CommonFunctionFactory(contribuciones).concat_pipeOperator();
        contribuciones.getFunctionRegistry().namedDescriptorBuilder("length")
                .setInvariantType(contribuciones.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.INTEGER))
                .setExactArgumentCount(1).register();
        contribuciones.getFunctionRegistry().registerAlternateKey("character_length", "length");
    }

    // Solo quita espacios
    @Override
    public String trimPattern(TrimSpec lado, boolean espacios) {

        if (!espacios) {
            return super.trimPattern(lado, false);
        }

        return switch (lado) {
            case BOTH -> "trim(?1)";
            case LEADING -> "ltrim(?1)";
            case TRAILING -> "rtrim(?1)";
        };
    }

    // Los nombres no se pueden escribir entre comillas
    @Override
    public char openQuote() {
        return ' ';
    }

    @Override
    public char closeQuote() {
        return ' ';
    }

    // No hay ORDER BY 1
    @Override
    public boolean supportsOrdinalSelectItemReference() {
        return false;
    }

    @Override
    public SqlAstTranslatorFactory getSqlAstTranslatorFactory() {
        return new StandardSqlAstTranslatorFactory() {
            @Override
            protected <T extends JdbcOperation> SqlAstTranslator<T> buildTranslator(SessionFactoryImplementor fabrica, Statement instruccion) {
                return new StandardSqlAstTranslator<T>(fabrica, instruccion) {
                    @Override
                    public void visitOffsetFetchClause(QueryPart consulta) {
                        renderLimitOffsetClause(consulta);
                    }
                };
            }
        };
    }

    @Override
    public void appendBooleanValueString(SqlAppender sql, boolean valor) {
        sql.appendSql(valor);
    }

    @Override
    public LimitHandler getLimitHandler() {
        return LimitOffsetLimitHandler.INSTANCE;
    }

    @Override
    public IdentityColumnSupport getIdentityColumnSupport() {
        return new IdentityColumnSupportImpl() {
            @Override
            public boolean supportsIdentityColumns() {
                return true;
            }

            @Override
            public boolean hasDataTypeInIdentityColumn() {
                return false;
            }

            @Override
            public String getIdentityColumnString(int tipo) {
                return "serial";
            }
        };
    }

    @Override
    public SequenceSupport getSequenceSupport() {
        return new SequenceSupport() {
            @Override
            public String getSelectSequenceNextValString(String secuencia) {
                return "nextval('" + secuencia + "')";
            }

            @Override
            public String getDropSequenceString(String secuencia) {
                return "drop sequence if exists " + secuencia;
            }
        };
    }

    @Override
    public String getQuerySequencesString() {
        return "show sequences";
    }

    @Override
    public SequenceInformationExtractor getSequenceInformationExtractor() {
        return new SequenceInformationExtractorLegacyImpl() {
            @Override
            protected String sequenceNameColumn() {
                return "secuencia";
            }

            @Override
            protected String sequenceIncrementColumn() {
                return "incremento";
            }

            @Override
            protected String sequenceCatalogColumn() {
                return null;
            }

            @Override
            protected String sequenceSchemaColumn() {
                return null;
            }

            @Override
            protected String sequenceStartValueColumn() {
                return null;
            }

            @Override
            protected String sequenceMinValueColumn() {
                return null;
            }

            @Override
            protected String sequenceMaxValueColumn() {
                return null;
            }
        };
    }

    // Las restricciones no tienen nombre
    @Override
    public String getAddForeignKeyConstraintString(
            String nombre, String[] columnas, String tabla, String[] clave, boolean aLaClavePrimaria
    ) {
        return " add foreign key (" + String.join(", ", columnas) + ") references " + tabla + " (" + String.join(", ", clave) + ")";
    }

    @Override
    public UniqueDelegate getUniqueDelegate() {
        return new AlterTableUniqueDelegate(this) {
            @Override
            public String getAlterTableToAddUniqueKeyCommand(UniqueKey clave, Metadata metadatos, SqlStringGenerationContext contexto) {
                return "create unique index " + clave.getName() + " on " + contexto.format(clave.getTable().getQualifiedTableName())
                        + " (" + clave.getColumns().stream().map(c -> c.getQuotedName(GeraSQLDialect.this)).collect(Collectors.joining(", ")) + ")";
            }
        };
    }

    @Override
    public boolean dropConstraints() {
        return false;
    }

    @Override
    public boolean supportsIfExistsBeforeTableName() {
        return true;
    }

    @Override
    public String getCascadeConstraintsString() {
        return " cascade";
    }

    @Override
    public DmlTargetColumnQualifierSupport getDmlTargetColumnQualifierSupport() {
        return DmlTargetColumnQualifierSupport.NONE;
    }

    @Override
    public boolean supportsColumnCheck() {
        return false;
    }

    @Override
    public boolean supportsTableCheck() {
        return false;
    }

    @Override
    public String currentLocalTimestamp() {
        return "cast(current_timestamp as timestamp)";
    }

    @Override
    public boolean supportsStandardCurrentTimestampFunction() {
        return true;
    }
}
