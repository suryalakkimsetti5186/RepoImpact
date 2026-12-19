package com.repoimpact.analysis;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseProblemException;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;

/** One place that decides how Java source is parsed, so every part of RepoImpact agrees. */
public final class Parsers {

    private Parsers() {
    }

    /** Parser settings: the newest Java syntax the bundled JavaParser understands. */
    public static ParserConfiguration configuration() {
        return new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE);
    }

    /** @throws IllegalArgumentException if the source does not parse */
    public static CompilationUnit parse(String source) {
        ParseResult<CompilationUnit> result = new JavaParser(configuration()).parse(source);
        return result.getResult()
                .filter(cu -> result.isSuccessful())
                .orElseThrow(() -> new IllegalArgumentException(firstProblem(result)));
    }

    public static String firstProblem(ParseResult<?> result) {
        return result.getProblems().stream().findFirst().map(Object::toString).map(Parsers::firstLine)
                .orElse("unknown parse error");
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
