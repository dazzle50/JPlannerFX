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
  /***************************************** constructor *****************************************/
  public FileLoad( PlanContext context, File file )
  {
    // read and validate a saved plan before replacing the open plan
    Utils.trace( "Starting to read '" + file.getPath() + "'" );

    try
    {
      var newPlan = read( file );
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
  }

  /******************************************** read *********************************************/
  static Plan read( File file ) throws Exception
  {
    // load and validate the complete document before returning the plan
    try ( var input = Files.newInputStream( file.toPath() ) )
    {
      var factory = XMLInputFactory.newInstance();
      factory.setProperty( XMLInputFactory.SUPPORT_DTD, false );
      factory.setProperty( XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false );
      var xml = factory.createXMLStreamReader( input );

      try
      {
        // validate the root and read the save metadata from its attributes
        if ( xml.nextTag() != XMLStreamConstants.START_ELEMENT || !XmlLabels.XML_JPLANNER.equals( xml.getLocalName() ) )
          throw new IOException( "Expected document root '" + XmlLabels.XML_JPLANNER + "'" );

        String savedBy = null;
        DateTime savedWhen = null;
        for ( int i = 0; i < xml.getAttributeCount(); i++ )
        {
          String attrib = xml.getAttributeLocalName( i );
          String value = xml.getAttributeValue( i );

          switch ( attrib )
          {
            case XmlLabels.XML_FORMAT, XmlLabels.XML_SAVENAME, XmlLabels.XML_SAVEWHERE -> {
              // use the opened file for its name and location
            }
            case XmlLabels.XML_SAVEUSER -> savedBy = value;
            case XmlLabels.XML_SAVEWHEN -> savedWhen = DateTime.parse( value );
            default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
          }
        }

        // the parser can still find malformed XML after the plan data
        Plan plan = processPlan( xml );
        while ( xml.hasNext() )
          xml.next();

        plan.setFilename( file.getName() );
        plan.setFileLocation( file.getCanonicalFile().getParentFile().getPath() );
        plan.setSavedBy( savedBy );
        plan.setSavedWhen( savedWhen );
        return plan;
      }
      finally
      {
        closeXmlReader( xml );
      }
    }
  }

  /***************************************** processPlan *****************************************/
  private static Plan processPlan( XMLStreamReader xml ) throws Exception
  {
    // read one direct plan-data element and ignore unused sections such as display data
    Plan plan = null;
    while ( xml.nextTag() == XMLStreamConstants.START_ELEMENT )
    {
      if ( XmlLabels.XML_PLAN_DATA.equals( xml.getLocalName() ) )
      {
        if ( plan != null )
          throw new IOException( "Duplicate plan-data section" );
        plan = new XmlPlanReader().read( xml );
      }
      else
        XmlTraversal.skipElement( xml );
    }
    if ( plan == null )
      throw new IOException( "Missing plan-data section" );
    return plan;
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

}
