/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/************************* Read and atomically write JPlannerFX plan files ***********************/
/*************************************************************************************************/

public final class PlanFile
{
  /***************************************** constructor *****************************************/
  private PlanFile()
  {
    // keep file operations static
  }

  /******************************************** read *********************************************/
  public static PlanLoadResult read( Path source ) throws IOException
  {
    // read a detached plan and collect diagnostics before returning it to the caller
    var report = new PlanLoadReport();
    XmlPlanReader.Read loaded;
    try ( var input = Files.newInputStream( source ) )
    {
      var factory = XMLInputFactory.newInstance();
      factory.setProperty( XMLInputFactory.SUPPORT_DTD, false );
      factory.setProperty( XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false );
      XMLStreamReader xml = null;
      try
      {
        xml = factory.createXMLStreamReader( input );
        loaded = readDocument( xml, report );
      }
      catch ( IOException | XMLStreamException | RuntimeException failure )
      {
        // keep the original exception for callers that need the cause or the XML parser location
        if ( failure instanceof XMLStreamException syntax )
        {
          IOException inputFailure = XmlTraversal.inputFailure( syntax );
          if ( inputFailure != null )
            throw inputFailure;
        }
        var location = failure instanceof XMLStreamException syntax ? syntax.getLocation() : null;
        if ( location == null && xml != null )
          location = xml.getLocation();
        report.error( location, failure );
        return new PlanLoadResult( source.toAbsolutePath(), null, report.diagnostics(), failure );
      }
      finally
      {
        if ( xml != null )
          closeXmlReader( xml );
      }
    }

    Plan plan = loaded.plan();
    // use the opened file for its name and location
    plan.setFilename( source.getFileName().toString() );
    plan.setFileLocation( source.toFile().getCanonicalFile().getParentFile().getPath() );
    return new PlanLoadResult( source.toAbsolutePath(), plan, report.diagnostics(), loaded.syntax() );
  }

  /**************************************** readDocument *****************************************/
  private static XmlPlanReader.Read readDocument( XMLStreamReader xml, PlanLoadReport report )
      throws IOException, XMLStreamException
  {
    // validate the root and read save metadata before loading the plan data
    if ( xml.nextTag() != XMLStreamConstants.START_ELEMENT || !XmlLabels.XML_JPLANNER.equals( xml.getLocalName() ) )
      throw new IOException( "Expected document root '" + XmlLabels.XML_JPLANNER + "'" );

    String savedBy = null;
    DateTime savedWhen = null;
    for ( int i = 0; i < xml.getAttributeCount(); i++ )
    {
      String attrib = xml.getAttributeLocalName( i );
      String value = xml.getAttributeValue( i );
      if ( xml.getAttributeNamespace( i ) != null )
      {
        report.unsupportedAttribute( xml, XmlLabels.XML_JPLANNER, null, xml.getAttributeName( i ).toString(), value );
        continue;
      }
      switch ( attrib )
      {
        case XmlLabels.XML_FORMAT, XmlLabels.XML_SAVENAME, XmlLabels.XML_SAVEWHERE -> {
          // the opened file supplies its name and location, and format is advisory
        }
        case XmlLabels.XML_SAVEUSER -> savedBy = value;
        case XmlLabels.XML_SAVEWHEN -> {
          if ( !value.isBlank() )
            try
            {
              savedWhen = DateTime.parse( value );
            }
            catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
            {
              report.record( xml.getLocation(), XmlLabels.XML_JPLANNER, null, attrib, value, failure.getMessage(),
                  "Left the saved time unset" );
            }
        }
        default -> report.unsupportedAttribute( xml, XmlLabels.XML_JPLANNER, null, attrib, value );
      }
    }

    var loaded = processPlan( xml, report );
    loaded.plan().setSavedBy( savedBy );
    loaded.plan().setSavedWhen( savedWhen );
    return loaded;
  }

  /***************************************** processPlan *****************************************/
  private static XmlPlanReader.Read processPlan( XMLStreamReader xml, PlanLoadReport report )
      throws IOException, XMLStreamException
  {
    // read one direct plan-data element and skip unsupported sections such as display data
    String namespace = xml.getNamespaceURI();
    Plan plan = null;
    try
    {
      while ( xml.hasNext() )
      {
        xml.next();
        if ( xml.isEndElement() )
          break;
        if ( !xml.isStartElement() )
        {
          report.unexpectedText( xml, XmlLabels.XML_JPLANNER, null );
          continue;
        }
        if ( XmlTraversal.skipForeignElement( xml, namespace, report, XmlLabels.XML_JPLANNER, null ) )
          continue;

        if ( XmlLabels.XML_PLAN_DATA.equals( xml.getLocalName() ) )
        {
          if ( plan != null )
            throw new IOException( "Duplicate plan-data section" );
          var loaded = new XmlPlanReader().readCandidate( xml, report, true );
          if ( loaded.syntax() != null )
            return loaded;
          plan = loaded.plan();
        }
        else
        {
          report.unsupportedElement( xml, XmlLabels.XML_JPLANNER, null );
          XmlTraversal.skipElement( xml );
        }
      }

      // validate the tail even after all plan records and the root were read
      while ( xml.hasNext() )
        xml.next();
    }
    catch ( XMLStreamException syntax )
    {
      if ( plan == null || XmlTraversal.inputFailure( syntax ) != null )
        throw syntax;
      report.recoveredSyntax( syntax, XmlLabels.XML_JPLANNER,
          "All plan records were read. Ignored the malformed content after plan-data." );
      return new XmlPlanReader.Read( plan, syntax );
    }
    if ( plan == null )
      throw new IOException( "Missing plan-data section" );
    return new XmlPlanReader.Read( plan, null );
  }

  /*************************************** closeXmlReader ****************************************/
  private static void closeXmlReader( XMLStreamReader xml )
  {
    // close the XML reader without masking a read failure
    try
    {
      xml.close();
    }
    catch ( XMLStreamException exception )
    {
      exception.printStackTrace();
    }
  }

  /******************************************** write ********************************************/
  public static Path write( Plan plan, Path file, String savedBy, DateTime savedWhen ) throws Exception
  {
    // write the complete plan to a temporary file before replacing the destination
    File target = file.toFile().getCanonicalFile();
    if ( target.exists() && ( !target.isFile() || !target.canWrite() ) )
      throw new IOException( "Could not write to '" + target.getPath() + "'" );

    var destination = target.toPath();
    var temporary = Files.createTempFile( destination.getParent(), ".jplanner-", ".tmp" );
    try
    {
      // finish and close the temporary file before replacing the destination
      try ( var writer = Files.newBufferedWriter( temporary, Charset.forName( XmlLabels.ENCODING ) );
          var xml = new XmlWriter( writer ) )
      {
        writeStartDocument( writer );
        writeMetadata( xml, target, savedBy, savedWhen );
        new XmlPlanWriter().write( plan, xml );
        // display-data persistence is not implemented
        xml.endDocument();
        xml.flush();
      }

      // an unsupported atomic replacement fails the save instead of risking the existing file
      Files.move( temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING );
      return destination;
    }
    catch ( Exception | Error failure )
    {
      // retain the original save failure if cleanup also fails
      try
      {
        Files.deleteIfExists( temporary );
      }
      catch ( IOException | SecurityException cleanup )
      {
        failure.addSuppressed( cleanup );
      }
      throw failure;
    }
  }

  /************************************** writeStartDocument *************************************/
  private static void writeStartDocument( BufferedWriter writer ) throws IOException
  {
    // write the XML declaration using the same character set as the output writer
    writer.write( "<?xml version=\"" + XmlLabels.VERSION + "\" encoding=\"" + XmlLabels.ENCODING + "\"?>" );
  }

  /**************************************** writeMetadata ****************************************/
  private static void writeMetadata( XmlWriter xml, File file, String savedBy, DateTime savedWhen ) throws IOException
  {
    // write the JPlannerFX metadata to the XML stream
    xml.startElement( XmlLabels.XML_JPLANNER );
    xml.attribute( XmlLabels.XML_FORMAT, XmlLabels.FORMAT );
    xml.attribute( XmlLabels.XML_SAVEUSER, savedBy );
    xml.attribute( XmlLabels.XML_SAVEWHEN, savedWhen );
    xml.attribute( XmlLabels.XML_SAVENAME, file.getName() );
    xml.attribute( XmlLabels.XML_SAVEWHERE, file.getParent() );
  }
}
