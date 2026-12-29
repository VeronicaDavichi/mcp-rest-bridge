package com.veronicadavichi.mcprestbridge.infra.config;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

/**
 * Adds {@code deleted_seq = 0} to SELECT/UPDATE/DELETE statements touching one
 * of the seven soft-delete tables. INSERT statements are untouched.
 *
 * <p>Existing qualified conditions are not duplicated. A parse failure is
 * fail-closed: the query is rejected instead of silently bypassing the filter.
 */
public class SoftDeleteInnerInterceptor implements InnerInterceptor {

    private static final Set<String> SOFT_DELETE_TABLES = Set.of(
            "mcp_tenant", "mcp_user", "mcp_client_token", "mcp_service",
            "mcp_service_auth_param", "mcp_tag", "mcp_tool");

    private static final Pattern UNQUALIFIED_DELETED_SEQ =
            Pattern.compile("(?i)(?<![.\\w])deleted_seq\\b");

    @Override
    public void beforeQuery(
            Executor executor,
            MappedStatement mappedStatement,
            Object parameter,
            RowBounds rowBounds,
            ResultHandler resultHandler,
            BoundSql boundSql) {
        applyRewrite(boundSql);
    }

    @Override
    public void beforePrepare(StatementHandler statementHandler, Connection connection, Integer transactionTimeout) {
        applyRewrite(statementHandler.getBoundSql());
    }

    private static void applyRewrite(BoundSql boundSql) {
        String original = boundSql.getSql();
        String rewritten = rewrite(original);
        if (!rewritten.equals(original)) {
            PluginUtils.mpBoundSql(boundSql).sql(rewritten);
        }
    }

    public static String rewrite(String sql) {
        Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(new StringReader(sql));
        } catch (JSQLParserException ex) {
            throw new IllegalStateException("Failed to parse SQL for soft-delete rewrite", ex);
        }
        boolean changed;
        if (statement instanceof Select select) {
            changed = rewriteSelect(select);
        } else if (statement instanceof Update update) {
            changed = rewriteUpdate(update);
        } else if (statement instanceof Delete delete) {
            changed = rewriteDelete(delete);
        } else {
            return sql;
        }
        return changed ? statement.toString() : sql;
    }

    private static boolean rewriteSelect(Select select) {
        if (select instanceof PlainSelect plainSelect) {
            return rewritePlainSelect(plainSelect);
        }
        if (select instanceof SetOperationList setOperationList) {
            boolean changed = false;
            for (Select child : setOperationList.getSelects()) {
                changed |= rewriteSelect(child);
            }
            return changed;
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            return rewriteSelect(parenthesedSelect.getSelect());
        }
        return false;
    }

    private static boolean rewritePlainSelect(PlainSelect plainSelect) {
        List<Table> tables = new ArrayList<>();
        collectTable(plainSelect.getFromItem(), tables);
        if (plainSelect.getJoins() != null) {
            for (Join join : plainSelect.getJoins()) {
                collectTable(join.getRightItem(), tables);
            }
        }
        boolean changed = false;
        for (Table table : tables) {
            String alias = aliasOf(table);
            if (!isSoftDeleteTable(table) || hasDeletedSeqCondition(plainSelect, alias)) {
                continue;
            }
            appendCondition(plainSelect.getWhere(), plainSelect::setWhere, alias);
            changed = true;
        }
        return changed;
    }

    private static boolean rewriteUpdate(Update update) {
        Table table = update.getTable();
        if (table == null || !isSoftDeleteTable(table) || hasDeletedSeqCondition(update.getWhere(), tableAlias(table))) {
            return false;
        }
        appendCondition(update.getWhere(), update::setWhere, aliasOf(table));
        return true;
    }

    private static boolean rewriteDelete(Delete delete) {
        Table table = delete.getTable();
        if (table == null || !isSoftDeleteTable(table) || hasDeletedSeqCondition(delete.getWhere(), tableAlias(table))) {
            return false;
        }
        appendCondition(delete.getWhere(), delete::setWhere, aliasOf(table));
        return true;
    }

    private static void appendCondition(
            Expression where, java.util.function.Consumer<Expression> setter, String alias) {
        String conditionSql = alias + ".deleted_seq = 0";
        try {
            Expression condition = CCJSqlParserUtil.parseCondExpression(conditionSql);
            if (where == null) {
                setter.accept(condition);
            } else {
                setter.accept(CCJSqlParserUtil.parseCondExpression("(" + where + ") AND " + conditionSql));
            }
        } catch (JSQLParserException ex) {
            throw new IllegalStateException("Failed to build soft-delete condition for " + alias, ex);
        }
    }

    private static void collectTable(FromItem fromItem, List<Table> tables) {
        if (fromItem instanceof Table table) {
            tables.add(table);
        }
    }

    private static boolean isSoftDeleteTable(Table table) {
        return SOFT_DELETE_TABLES.contains(normalizeTableName(table.getName()));
    }

    private static String normalizeTableName(String name) {
        return name == null ? "" : name.replace("`", "").replace("\"", "").toLowerCase(Locale.ROOT);
    }

    private static String aliasOf(Table table) {
        if (table.getAlias() != null && table.getAlias().getName() != null) {
            return table.getAlias().getName();
        }
        return table.getName();
    }

    private static String tableAlias(Table table) {
        return aliasOf(table);
    }

    private static boolean hasDeletedSeqCondition(Expression where, String alias) {
        return hasDeletedSeqCondition(where, List.of(), alias);
    }

    private static boolean hasDeletedSeqCondition(PlainSelect plainSelect, String alias) {
        List<Join> joins = plainSelect.getJoins() == null ? List.of() : plainSelect.getJoins();
        return hasDeletedSeqCondition(plainSelect.getWhere(), joins, alias);
    }

    private static boolean hasDeletedSeqCondition(Expression where, List<Join> joins, String alias) {
        StringBuilder text = new StringBuilder();
        if (where != null) {
            text.append(where).append(' ');
        }
        for (Join join : joins) {
            if (join.getOnExpressions() != null) {
                join.getOnExpressions().forEach(expression -> text.append(expression).append(' '));
            }
        }
        String combined = text.toString();
        if (Pattern.compile("(?i)\\b" + Pattern.quote(alias) + "\\.deleted_seq\\b").matcher(combined).find()) {
            return true;
        }
        return UNQUALIFIED_DELETED_SEQ.matcher(combined).find();
    }
}
