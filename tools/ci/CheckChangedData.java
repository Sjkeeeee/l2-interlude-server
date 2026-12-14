import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Validates the syntax of changed, tracked Interlude datapack/config files. */
class CheckChangedData
{
    private static final String DIST = "L2J_Mobius_CT_0_Interlude/dist/";
    private static final String[] ROOTS = { DIST + "game/data/", DIST + "game/config/", DIST + "login/config/" };

    private static List<String> changed(String base) throws IOException, InterruptedException
    {
        if (!base.matches("[0-9a-f]{40}"))
        {
            throw new IllegalArgumentException("Expected a full base commit SHA");
        }
        var cmd = new ArrayList<>(List.of("git", "diff", "--name-only", "-z", "--no-renames", "--diff-filter=AMT",
            base, "HEAD", "--"));
        cmd.addAll(List.of(ROOTS));
        var process = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String paths;
        try (var input = process.getInputStream())
        {
            paths = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.waitFor() != 0)
        {
            throw new IOException("Unable to read changed paths");
        }
        return List.of(paths.split("\0"));
    }

    private static void validateXml(Path file) throws Exception
    {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new DefaultHandler()
        {
            @Override
            public void error(SAXParseException error) throws SAXParseException
            {
                throw error;
            }

            @Override
            public void fatalError(SAXParseException error) throws SAXParseException
            {
                throw error;
            }
        });
        try (var input = Files.newInputStream(file))
        {
            parser.parse(input);
        }
    }

    private static void validateIni(Path file) throws IOException
    {
        // Mobius ConfigReader uses java.util.Properties, not a section-based INI parser.
        var properties = new Properties()
        {
            @Override
            public synchronized Object put(Object key, Object value)
            {
                if (containsKey(key))
                {
                    throw new IllegalArgumentException("duplicate property");
                }
                return super.put(key, value);
            }
        };
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
        {
            properties.load(reader);
        }
    }

    public static void main(String[] args) throws Exception
    {
        if (args.length != 1)
        {
            System.err.println("Usage: java tools/ci/CheckChangedData.java BASE_COMMIT_SHA");
            System.exit(2);
        }

        int checked = 0;
        int failed = 0;
        var cwd = Path.of("").toRealPath();
        for (String name : changed(args[0]))
        {
            if (!name.endsWith(".xml") && !name.endsWith(".ini"))
            {
                continue;
            }

            var path = Path.of(name);
            checked++;
            try
            {
                if (Files.isSymbolicLink(path) || !path.toRealPath().equals(cwd.resolve(path).normalize()) || !Files.isRegularFile(path))
                {
                    throw new IOException("expected a regular file beneath the checkout");
                }
                if (name.endsWith(".xml"))
                {
                    validateXml(path);
                }
                else
                {
                    validateIni(path);
                }
            }
            catch (Exception error)
            {
                failed++;
                // Exceptions may quote input data; report the file and location only.
                String detail = error instanceof SAXParseException syntax
                    ? "XML syntax at line " + syntax.getLineNumber() + ", column " + syntax.getColumnNumber()
                    : error instanceof IllegalArgumentException && name.endsWith(".ini")
                        ? "invalid properties syntax or duplicate key"
                        : "cannot validate file";
                System.err.printf("%s: %s%n", name, detail);
            }
        }
        System.out.printf("Checked %d changed XML/INI files; %d failed.%n", checked, failed);
        if (failed != 0)
        {
            System.exit(1);
        }
    }
}
