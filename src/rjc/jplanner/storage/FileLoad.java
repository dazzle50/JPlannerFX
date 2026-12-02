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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.Plan;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;
import rjc.table.signal.ObservableStatus.Level;

/*************************************************************************************************/
/**************** Load previously saved in XML format Plan from specified file *******************/
/*************************************************************************************************/

public class FileLoad
{
  private XMLStreamReader m_xml;
  private String          m_savedBy;   // who saved the file
  private DateTime        m_savedWhen; // when file was saved

  /***************************************** constructor *****************************************/
  public FileLoad( PlanContext context, File file )
  {
    // read and validate a saved plan before replacing the open plan
    Utils.trace( "Starting to read '" + file.getPath() + "'" );

    try ( var input = Files.newInputStream( file.toPath() ) )
    {
      // open file as XML stream
      var factory = XMLInputFactory.newInstance();
      factory.setProperty( XMLInputFactory.SUPPORT_DTD, false );
      factory.setProperty( XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false );
      m_xml = factory.createXMLStreamReader( input );

      // check file is a valid JPlannerFX XML file and process its attributes
      processJPlanner();

      // validate the whole document before replacing the current plan
      var newPlan = processPlan();
      while ( m_xml.hasNext() )
        m_xml.next();

      newPlan.setFilename( file.getName() );
      newPlan.setFileLocation( file.getCanonicalFile().getParentFile().getPath() );
      newPlan.setSavedBy( m_savedBy );
      newPlan.setSavedWhen( m_savedWhen );
      context.getGui().closePlanWindows();
      context.replacePlan( newPlan );

      context.getStatus().update( Level.INFO, "Opened '" + file.getPath() + "'" );
      Utils.trace( "Successfully read '" + file.getPath() + "'", newPlan );
    }
    catch ( Exception exception )
    {
      // problem was encountered processing the file
      context.getStatus().update( Level.ERROR, "Error reading '" + file.getPath() + "' : " + exception.getMessage() );
      Utils.trace( "ERROR reading '" + file.getPath() + "'", exception );
    }
    finally
    {
      closeXmlReader();
    }
  }

  /*************************************** processJPlanner ***************************************/
  private void processJPlanner() throws Exception
  {
    // validate the document root and read its save metadata
    if ( m_xml.nextTag() != XMLStreamConstants.START_ELEMENT || !XmlLabels.XML_JPLANNER.equals( m_xml.getLocalName() ) )
      throw new IOException( "Expected document root '" + XmlLabels.XML_JPLANNER + "'" );

    // document-level attributes include format version and compatibility information
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        case XmlLabels.XML_FORMAT -> {
          // ignored for now
        }
        case XmlLabels.XML_SAVENAME -> {
          // ignored
        }
        case XmlLabels.XML_SAVEWHERE -> {
          // ignored
        }
        case XmlLabels.XML_SAVEUSER -> m_savedBy = value;
        case XmlLabels.XML_SAVEWHEN -> m_savedWhen = DateTime.parse( value );
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }
  }

  /***************************************** processPlan *****************************************/
  private Plan processPlan() throws Exception
  {
    // read one direct plan-data element and ignore unused sections such as display data
    Plan plan = null;
    while ( m_xml.nextTag() == XMLStreamConstants.START_ELEMENT )
    {
      if ( XmlLabels.XML_PLAN_DATA.equals( m_xml.getLocalName() ) )
      {
        if ( plan != null )
          throw new IOException( "Duplicate plan-data section" );
        plan = new XmlPlanReader().read( m_xml );
      }
      else
        skipSection();
    }
    if ( plan == null )
      throw new IOException( "Missing plan-data section" );
    return plan;
  }

  /***************************************** skipSection *****************************************/
  private void skipSection() throws XMLStreamException
  {
    // consume the current XML section through its matching closing tag
    int depth = 1;
    while ( depth != 0 )
    {
      switch ( m_xml.next() )
      {
        case XMLStreamConstants.START_ELEMENT -> depth++;
        case XMLStreamConstants.END_ELEMENT -> depth--;
        default -> {
        }
      }
    }
  }

  /*************************************** closeXmlReader ****************************************/
  private void closeXmlReader()
  {
    // close XML reader without changing constructor control flow
    if ( m_xml == null )
      return;

    try
    {
      m_xml.close();
    }
    catch ( XMLStreamException exception )
    {
      exception.printStackTrace();
    }
  }

}
